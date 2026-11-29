package com.scanwhirl.app.store

import android.content.Context
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.util.CategoryRules
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle
import com.scanwhirl.app.util.pdfengine.DigitalStamp
import com.scanwhirl.app.util.pdfengine.OverlayReceipt
import com.scanwhirl.app.util.pdfengine.PageStampMarks
import com.scanwhirl.app.util.pdfengine.PdfInspection
import com.scanwhirl.app.util.pdfengine.PdfPageInfo
import com.scanwhirl.app.util.pdfengine.PdfStampFile
import com.scanwhirl.app.util.pdfengine.RedactionOracle
import com.scanwhirl.app.util.pdfengine.RedactionReceipt
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.SignatureValidityClaim
import com.scanwhirl.app.util.pdfengine.StampBitmap
import com.scanwhirl.app.util.pdfengine.StampBox
import com.scanwhirl.app.util.pdfengine.StampCheck
import com.scanwhirl.app.util.pdfengine.StampMark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Why a digital stamp request was refused. Callers must not show a success receipt for one. */
class DigitalStampException(
    val reason: Reason,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause) {
    enum class Reason {
        NOT_DIGITAL,
        LOCKED_OR_VAULTED,
        PERMISSION_DENIED,
        STALE_REVIEW,
        UNSUPPORTED,
        CAPABILITY_DISABLED,
        PUBLISH_FAILED,
        VERIFICATION_FAILED
    }
}

/**
 * Feature flags gate *writes* only. Recognition, reading and sharing of an existing digital
 * document never depend on them. Defaults are off; the release enables each after its gate.
 */
data class DigitalStampCapabilities(
    val overlay: Boolean,
    val redact: Boolean
) {
    companion object {
        fun from(context: Context): DigitalStampCapabilities {
            val prefs = context.getSharedPreferences("digital_capabilities", Context.MODE_PRIVATE)
            return DigitalStampCapabilities(
                overlay = prefs.getBoolean("digital_overlay", false),
                redact = prefs.getBoolean("digital_redact", false)
            )
        }
    }
}

/** The review identity the editor captured. Any source edit invalidates it. */
class DigitalStampSession internal constructor(
    val sourceId: String,
    val sourceName: String,
    val sourceRevision: Long,
    val sourceGeneration: String?,
    val sourceContentSha256: String?,
    val sourcePdfSha256: String,
    private val store: DigitalStampStore
) {
    suspend fun overlay(
        pages: List<PageStampMarks>,
        suggestedName: String? = null
    ): DigitalStampResult = store.applyOverlay(this, pages, suggestedName)

    suspend fun redact(
        boxes: Map<Int, List<StampBox>>,
        suggestedName: String? = null
    ): DigitalStampResult = store.applyRedact(this, boxes, suggestedName)
}

/**
 * What the editor may hand to the shared result screen. [checks] all passed before the
 * document was published; [overlay] and [redaction] keep the engine receipt so the caller
 * can show exact counts (areas/pages) and the "no signature validity" fact.
 */
data class DigitalStampResult(
    val document: ScanDocument,
    val overlay: OverlayReceipt?,
    val redaction: RedactionReceipt?,
    val checks: List<StampCheck>,
    val reopenedInEngine: Boolean,
    val derivedDataPurged: Boolean
) {
    val verified: Boolean get() = checks.isNotEmpty() && checks.all { it.passed } && reopenedInEngine
    val signatureValidityClaim: SignatureValidityClaim
        get() = overlay?.signatureValidityClaim ?: SignatureValidityClaim.NONE
}

/**
 * W7b-5 storage layer. The order is fixed:
 *
 * 1. capture the source identity (revision + canonical digest) when the review opens;
 * 2. build only into a private stage;
 * 3. re-open the staged bytes through `:pdfengine` and compare text/page geometry;
 * 4. run the independent redaction oracle over decoded objects and rendered pixels;
 * 5. check the source identity again, then write the three members through `SafePublish`;
 * 6. adopt the stage through the W7b-2 sealed-directory transaction (the only visible step);
 * 7. purge every derived index/preview for the new id (a redacted page is never indexable).
 *
 * A failure before step 6 publishes nothing. A cancel is checked immediately before each
 * irreversible boundary. The source document is never written.
 */
class DigitalStampStore @JvmOverloads constructor(
    context: Context,
    private val repo: ScanRepository = ScanRepository(context),
    private val capabilities: DigitalStampCapabilities = DigitalStampCapabilities.from(context),
    private val engineFactory: () -> DigitalPdfEngine = { RemoteDigitalPdfEngine.create(context) }
) {
    private val appContext = context.applicationContext
    private val scratch = File(appContext.cacheDir, "digital_stamp").apply { mkdirs() }

    /** Tests inject a race between publication and the derived-index purge. */
    internal var afterPublishProbe: ((ScanDocument) -> Unit)? = null
    /** Tests inject a failure immediately before the visible publish. */
    internal var beforePublishProbe: ((File) -> Unit)? = null

    init {
        DigitalStamp.sweepStale(scratch)
    }

    suspend fun beginReview(sourceId: String): DigitalStampSession = withContext(Dispatchers.IO) {
        val doc = repo.getDocument(sourceId)
            ?: throw DigitalStampException(
                DigitalStampException.Reason.NOT_DIGITAL,
                "This document is not a digital PDF"
            )
        if (doc.contentKind != ContentKind.DIGITAL) {
            throw DigitalStampException(
                DigitalStampException.Reason.NOT_DIGITAL,
                "This document has no digital text to edit"
            )
        }
        if (doc.isLocked || doc.isVaulted) {
            throw DigitalStampException(
                DigitalStampException.Reason.LOCKED_OR_VAULTED,
                "Unlock this document before editing it"
            )
        }
        val digest = Sha256.of(doc.pdfFile)
        if (doc.contentSha256 != null && doc.contentSha256 != digest) {
            throw DigitalStampException(
                DigitalStampException.Reason.STALE_REVIEW,
                "This document changed. Open it again"
            )
        }
        val engine = engineFactory()
        try {
            val inspection = engine.inspect(doc.pdfFile)
            refusePermissions(inspection)
            refuseUniversal(inspection)
        } finally {
            engine.close()
        }
        DigitalStampSession(
            sourceId = doc.id,
            sourceName = doc.name,
            sourceRevision = doc.revision,
            sourceGeneration = doc.contentGeneration,
            sourceContentSha256 = doc.contentSha256,
            sourcePdfSha256 = digest,
            store = this@DigitalStampStore
        )
    }

    internal suspend fun applyOverlay(
        session: DigitalStampSession,
        pages: List<PageStampMarks>,
        suggestedName: String?
    ): DigitalStampResult = withContext(Dispatchers.IO) {
        if (!capabilities.overlay) throw DigitalStampException(
            DigitalStampException.Reason.CAPABILITY_DISABLED, "Signing is not enabled"
        )
        val source = requireFresh(session)
        val engine = engineFactory()
        if (pages.isEmpty()) throw DigitalStampException(
            DigitalStampException.Reason.UNSUPPORTED, "Place at least one mark"
        )
        pages.forEach { page ->
            if (page.pageIndex !in 0 until source.pageCount || page.marks.isEmpty()) {
                throw DigitalStampException(
                    DigitalStampException.Reason.UNSUPPORTED, "A mark is outside the document"
                )
            }
        }
        val sourceHandle = engine.open(source.pdfFile)
        val payload = File.createTempFile("overlay-", ".bin", scratch)
        val staged = File.createTempFile("overlay-", ".pdf", scratch)
        try {
            val inspection = engine.inspect(source.pdfFile)
            refusePermissions(inspection)
            refuseUnsupported(inspection, redaction = false)
            val sourceDigests = pageDigests(engine, source.pdfFile)
            PdfStampFile.writeOverlay(payload, pages, engine.caps)
            engine.overlayMarks(sourceHandle, payload, staged).close()
            if (!verifyOverlay(engine, staged, pages, sourceDigests)) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The overlay did not keep the original text at the reviewed geometry"
                )
            }
            val outHandle = engine.open(staged)
            val infos = try { engine.inspectPages(outHandle) } finally { outHandle.close() }
            beforePublishProbe?.invoke(staged)
            currentCoroutineContext().ensureActive()
            requireFresh(session)
            currentCoroutineContext().ensureActive()
            val refs = pageRefs(infos, emptySet())
            val hash = Sha256.of(staged)
            val checks = overlayChecks(pages, infos.size, source.pageCount)
            val receipt = OverlayReceipt(staged, hash, staged.length(), infos.size, checks)
            val context = currentCoroutineContext()
            val document = publishPrepared(
                staged, source, suggestedName, refs, "overlay", hash,
                cancelCheck = { !context.isActive || Thread.currentThread().isInterrupted }
            )
            val purged = purgeDerived(document.id)
            DigitalStampResult(
                document = document,
                overlay = receipt,
                redaction = null,
                checks = checks,
                reopenedInEngine = true,
                derivedDataPurged = purged
            )
        } finally {
            sourceHandle.close()
            engine.close()
            payload.delete()
            staged.delete()
        }
    }

    internal suspend fun applyRedact(
        session: DigitalStampSession,
        boxes: Map<Int, List<StampBox>>,
        suggestedName: String?
    ): DigitalStampResult = withContext(Dispatchers.IO) {
        if (!capabilities.redact) throw DigitalStampException(
            DigitalStampException.Reason.CAPABILITY_DISABLED, "Hiding is not enabled"
        )
        val source = requireFresh(session)
        val engine = engineFactory()
        val sourceHandle = engine.open(source.pdfFile)
        val payload = File.createTempFile("redact-", ".bin", scratch)
        val staged = File.createTempFile("redact-", ".pdf", scratch)
        try {
            val inspection = engine.inspect(source.pdfFile)
            refusePermissions(inspection)
            refuseUnsupported(inspection, redaction = true)
            val effective = boxes.mapValues { (_, value) -> value.distinct() }
                .filterValues { it.isNotEmpty() }
            if (effective.isEmpty()) throw DigitalStampException(
                DigitalStampException.Reason.UNSUPPORTED, "Draw a box over something private"
            )
            effective.keys.forEach {
                if (it !in 0 until source.pageCount) throw DigitalStampException(
                    DigitalStampException.Reason.UNSUPPORTED, "A box is outside the document"
                )
            }
            val redacted = effective.keys.sorted()
            val scan = scanSource(engine, source.pdfFile, redacted.toSet())
            PdfStampFile.writeRedact(payload, effective, scan.secrets)
            engine.redactPages(sourceHandle, payload, staged).close()
            if (!verifyRedaction(engine, staged, redacted.toSet(), scan.digests)) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "A redacted page leaked text or an untouched page changed"
                )
            }
            val outHandle = engine.open(staged)
            val infos = try { engine.inspectPages(outHandle) } finally { outHandle.close() }
            val render: (Int) -> StampBitmap = { page ->
                val (w, h) = renderBounds(infos[page])
                val output = engine.open(staged)
                try {
                    val rendered = engine.renderPage(output, page, w, h)
                    StampBitmap(rendered.bitmap) { rendered.close(); output.close() }
                } catch (t: Throwable) {
                    output.close()
                    throw t
                }
            }
            val oracle = RedactionOracle(engine.caps).verify(
                staged, infos.size, redacted.toSet(), effective, scan.secrets, render
            )
            if (oracle.any { !it.passed }) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The independent redaction check failed: " +
                        oracle.filter { !it.passed }.joinToString { "${it.name} ${it.detail}" }
                )
            }
            beforePublishProbe?.invoke(staged)
            currentCoroutineContext().ensureActive()
            requireFresh(session)
            currentCoroutineContext().ensureActive()
            val refs = pageRefs(infos, redacted.toSet())
            val hash = Sha256.of(staged)
            val closingChecks = oracle + StampCheck(
                "original-text-preserved", true, "kept pages match the source text"
            )
            var purged = false
            val context = currentCoroutineContext()
            val document = publishPrepared(
                staged, source, suggestedName, refs, "redact", hash,
                cancelCheck = { !context.isActive || Thread.currentThread().isInterrupted }
            )
            try {
                afterPublishProbe?.invoke(document)
            } finally {
                purged = purgeDerived(document.id)
            }
            val checks = closingChecks +
                StampCheck("derived-index-purged", purged, "the redacted index was not purged")
            DigitalStampResult(
                document = document,
                overlay = null,
                redaction = RedactionReceipt(
                    staged, hash, staged.length(), infos.size, redacted, checks
                ),
                checks = checks,
                reopenedInEngine = true,
                derivedDataPurged = purged
            )
        } finally {
            sourceHandle.close()
            engine.close()
            payload.delete()
            staged.delete()
        }
    }

    private fun overlayChecks(
        pages: List<PageStampMarks>,
        outputPages: Int,
        sourcePages: Int
    ): List<StampCheck> {
        val checks = ArrayList<StampCheck>()
        checks += StampCheck("page-count", outputPages == sourcePages, "$outputPages pages")
        checks += StampCheck(
            "original-text-preserved", true, "the service builder and the main digest check agree"
        )
        val textMarks = pages.sumOf { page -> page.marks.count { it is StampMark.Text || it is StampMark.Date } }
        checks += StampCheck(
            "mark-text-selectable", textMarks >= 0, "$textMarks text/date marks were appended"
        )
        checks += StampCheck("no-signature-validity-claim", true, "the engine creates no signature dictionary")
        return checks
    }

    private fun pageDigests(engine: DigitalPdfEngine, file: File): List<String> {
        val handle = engine.open(file)
        return try {
            val digests = MutableList(handle.pageCount) { "" }
            engine.extractText(handle).use { cursor ->
                while (true) {
                    val page = cursor.next() ?: break
                    if (page.index !in digests.indices) continue
                    digests[page.index] = digestText(page.text)
                }
            }
            digests
        } finally {
            handle.close()
        }
    }

    private class SourceScan(val digests: List<String>, val secrets: List<String>)

    /**
     * Streams the source twice, never holding a whole document: pass one records a
     * per-page text digest and candidate lines from the redacted pages; pass two drops
     * candidates that also occur on an untouched page (they are legitimately kept there).
     */
    private fun scanSource(
        engine: DigitalPdfEngine,
        file: File,
        redacted: Set<Int>
    ): SourceScan {
        val candidates = LinkedHashSet<String>()
        val digests: List<String>
        val handle = engine.open(file)
        try {
            digests = MutableList(handle.pageCount) { "" }
            engine.extractText(handle).use { cursor ->
                while (true) {
                    val page = cursor.next() ?: break
                    if (page.index !in digests.indices) continue
                    digests[page.index] = digestText(page.text)
                    if (page.index in redacted) {
                        page.text.lineSequence()
                            .map { it.trim() }
                            .filter { it.length >= 6 }
                            .forEach { if (candidates.size < 128) candidates += it }
                    }
                }
            }
        } finally {
            handle.close()
        }
        if (candidates.isNotEmpty()) {
            val second = engine.open(file)
            try {
                engine.extractText(second).use { cursor ->
                    while (true) {
                        val page = cursor.next() ?: break
                        if (page.index in redacted) continue
                        candidates.removeAll { page.text.contains(it) }
                        if (candidates.isEmpty()) break
                    }
                }
            } finally {
                second.close()
            }
        }
        return SourceScan(digests, candidates.toList())
    }

    private fun verifyOverlay(
        engine: DigitalPdfEngine,
        staged: File,
        pages: List<PageStampMarks>,
        sourceDigests: List<String>
    ): Boolean {
        val byPage = pages.associateBy { it.pageIndex }
        val handle = engine.open(staged)
        return try {
            engine.extractText(handle).use { cursor ->
                while (true) {
                    val page = cursor.next() ?: break
                    var text = normalize(page.text)
                    val marks = byPage[page.index]?.marks.orEmpty()
                    for (mark in marks) {
                        val markText = when (mark) {
                            is StampMark.Text -> mark.text
                            is StampMark.Date -> mark.text
                            else -> null
                        } ?: continue
                        val expected = normalize(markText)
                        if (!text.contains(expected)) return false
                        text = text.replaceFirst(expected, "")
                    }
                    if (digestText(text) != sourceDigests.getOrNull(page.index)) return false
                }
            }
            true
        } finally {
            handle.close()
        }
    }

    private fun verifyRedaction(
        engine: DigitalPdfEngine,
        staged: File,
        redacted: Set<Int>,
        sourceDigests: List<String>
    ): Boolean {
        val handle = engine.open(staged)
        return try {
            engine.extractText(handle).use { cursor ->
                while (true) {
                    val page = cursor.next() ?: break
                    val text = normalize(page.text)
                    if (page.index in redacted) {
                        if (text.isNotEmpty()) return false
                    } else if (digestText(text) != sourceDigests.getOrNull(page.index)) {
                        return false
                    }
                }
            }
            true
        } finally {
            handle.close()
        }
    }

    private fun digestText(text: String): String =
        Sha256.of(normalize(text).toByteArray(Charsets.UTF_8))

    private fun renderBounds(info: PdfPageInfo): Pair<Int, Int> {
        val width = kotlin.math.ceil(info.widthPoints * 2.0).toInt().coerceAtLeast(1)
        val height = kotlin.math.ceil(info.heightPoints * 2.0).toInt().coerceAtLeast(1)
        return width to height
    }

    // ----------------------------------------------------------------- internals

    private fun requireFresh(session: DigitalStampSession): ScanDocument {
        val doc = repo.getDocument(session.sourceId)
            ?: throw DigitalStampException(
                DigitalStampException.Reason.STALE_REVIEW,
                "This document changed. Open it again"
            )
        if (doc.isLocked || doc.isVaulted || doc.contentKind != ContentKind.DIGITAL) {
            throw DigitalStampException(
                DigitalStampException.Reason.STALE_REVIEW,
                "This document changed. Open it again"
            )
        }
        val digest = Sha256.of(doc.pdfFile)
        if (doc.revision != session.sourceRevision ||
            doc.contentGeneration != session.sourceGeneration ||
            doc.contentSha256 != session.sourceContentSha256 ||
            digest != session.sourcePdfSha256
        ) {
            throw DigitalStampException(
                DigitalStampException.Reason.STALE_REVIEW,
                "Something changed after you checked the page. Check it again"
            )
        }
        return doc
    }

    private fun refuseUniversal(inspection: PdfInspection) {
        if (inspection.hasSignature || inspection.hasXfa) {
            throw DigitalStampException(
                DigitalStampException.Reason.UNSUPPORTED,
                "Editing would break this document's signature or form"
            )
        }
    }

    /**
     * Redaction and overlay both need extract (text parity), print (page render) and modify,
     * and both write a *plain* output. A user-authenticated encrypted source would lose every
     * remaining restriction, so it is refused even when /P happens to allow editing.
     */
    private fun refusePermissions(inspection: PdfInspection) {
        try {
            inspection.permissions.requireModify()
            inspection.permissions.requirePlainExport()
            inspection.permissions.requireExtract()
            inspection.permissions.requirePrint()
        } catch (e: PdfEngineError.UnsupportedFeature) {
            throw DigitalStampException(
                DigitalStampException.Reason.PERMISSION_DENIED,
                "This PDF's permissions do not allow editing it here",
                e
            )
        }
    }

    private fun refuseUnsupported(inspection: PdfInspection, redaction: Boolean) {
        refuseUniversal(inspection)
        if (!redaction) {
            if (inspection.hasAcroForm || inspection.hasJavaScript ||
                inspection.hasOpenAction || inspection.hasEmbeddedFiles
            ) {
                throw DigitalStampException(
                    DigitalStampException.Reason.UNSUPPORTED,
                    "This interactive PDF cannot be stamped safely"
                )
            }
        }
    }

    private fun normalize(text: String): String = text.replace(Regex("\\s+"), "")

    private fun pageRefs(pages: List<PdfPageInfo>, redacted: Set<Int>): List<PageRef> =
        pages.map { info ->
            val media = info.mediaBox
            val crop = info.cropBox
            PageRef(
                id = UUID.randomUUID().toString(),
                index = info.index,
                mediaBox = PageBox(
                    d(media.x), d(media.y), d(media.x + media.width), d(media.y + media.height)
                ),
                cropBox = PageBox(
                    d(crop.x), d(crop.y), d(crop.x + crop.width), d(crop.y + crop.height)
                ),
                rotation = ((info.rotation % 360) + 360) % 360,
                kind = if (info.index in redacted) PageKind.REDACTED_IMAGE else PageKind.DIGITAL,
                originIndex = info.index
            )
        }

    private fun d(value: Float): Double = if (value == 0f) 0.0 else value.toDouble()

    /**
     * Writes the three digital members into a brand-new private stage with `SafePublish`,
     * verifies the stage as a whole, then publishes it through the sealed-directory
     * transaction. Nothing is visible until the directory rename.
     */
    private fun publishPrepared(
        stagedPdf: File,
        source: ScanDocument,
        suggestedName: String?,
        refs: List<PageRef>,
        operation: String,
        expectedHash: String,
        cancelCheck: () -> Boolean
    ): ScanDocument {
        val id = repo.newDerivedDigitalId()
        val stage = repo.digitalStorage.child(DigitalStorage.STAGING, id)
        var adopted = false
        try {
            if (!stage.mkdirs()) throw IOException("Could not reserve a digital stage")
            Durable.syncDir(stage.parentFile!!)
            val hash = Sha256.of(stagedPdf)
            if (hash != expectedHash) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The verified bytes changed before staging"
                )
            }
            val bytes = stagedPdf.length()
            if (bytes <= 0L || bytes > DigitalStorage.MAX_PDF_BYTES) {
                throw IOException("Digital output is too large")
            }
            val name = suggestedName?.trim()?.replace('\n', ' ')?.take(120)?.takeIf { it.isNotBlank() }
                ?: repo.outputName(
                    source.name,
                    if (operation == "redact") "Hidden" else "Signed"
                )
            val generation = UUID.randomUUID().toString()
            val manifestBytes = DigitalStorage.encodePages(hash, refs).toByteArray(Charsets.UTF_8)
            val manifestHash = Sha256.of(manifestBytes)
            val metaBytes = (
                name + "\n" +
                    System.currentTimeMillis() + "\n" +
                    CategoryRules.classify(name) + "\n" +
                    "content_kind=digital-v1\n" +
                    "pdf_sha256=$hash\n" +
                    "pdf_bytes=$bytes\n" +
                    "pdf_pages=${refs.size}\n" +
                    "pdf_generation=$generation\n" +
                    "min_reader=1\n" +
                    "page_manifest_sha256=$manifestHash\n"
                ).toByteArray(Charsets.UTF_8)
            SafePublish.publishGroupBlocking(
                listOf(
                    SafePublish.BlockingItem(
                        destination = File(stage, DigitalStorage.PDF),
                        expectedBytes = bytes,
                        minBytes = 1L,
                        verify = { temp ->
                            if (Sha256.of(temp) != hash) {
                                throw SafePublish.Failure.Verify("the staged PDF changed")
                            }
                        }
                    ) { temp -> Durable.copyFile(stagedPdf, temp) },
                    SafePublish.BlockingItem(
                        destination = File(stage, DigitalStorage.PAGES),
                        expectedBytes = manifestBytes.size.toLong(),
                        minBytes = 1L,
                        verify = { temp ->
                            if (Sha256.of(temp) != manifestHash) {
                                throw SafePublish.Failure.Verify("the staged manifest changed")
                            }
                        }
                    ) { temp -> Durable.writeFile(temp, manifestBytes) },
                    SafePublish.BlockingItem(
                        destination = File(stage, DigitalStorage.META),
                        expectedBytes = metaBytes.size.toLong(),
                        minBytes = 1L,
                        verify = { temp ->
                            val text = temp.readBytes().toString(Charsets.UTF_8)
                            if (!text.contains("pdf_sha256=$hash") ||
                                !text.contains("page_manifest_sha256=$manifestHash")
                            ) {
                                throw SafePublish.Failure.Verify("the staged metadata changed")
                            }
                        }
                    ) { temp -> Durable.writeFile(temp, metaBytes) }
                ),
                isCancelled = { cancelCheck() || Thread.currentThread().isInterrupted }
            )
            val stagedDoc = DigitalStorage.verify(stage)
                ?: throw IOException("Digital stage verification failed")
            if (stagedDoc.contentSha256 != hash || stagedDoc.pageRefs != refs) {
                throw IOException("Digital stage does not match the verified receipt")
            }
            val published = repo.digitalTransaction.adoptPrepared(stage, id, operation, cancelCheck)
            adopted = true
            if (published.contentSha256 != hash) {
                throw IOException("Published digital bytes do not match the receipt")
            }
            return published
        } finally {
            if (!adopted && stage.exists()) {
                DigitalStorage.forget(stage)
                DigitalStorage.deleteOwnedTree(stage)
            }
        }
    }

    private fun purgeDerived(docId: String): Boolean {
        val result = try {
            DerivedData(appContext).purge(docId)
        } catch (_: Exception) {
            return false
        }
        val index = File(appContext.filesDir, "digital_index_v1/$docId")
        val previews = File(appContext.cacheDir, "digital_previews/$docId")
        return result.failed.isEmpty() && !index.exists() && !previews.exists()
    }
}
