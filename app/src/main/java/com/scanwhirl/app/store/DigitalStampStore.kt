package com.scanwhirl.app.store

import android.content.Context
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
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
import com.scanwhirl.app.util.pdfengine.RedactionReceipt
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.SignatureValidityClaim
import com.scanwhirl.app.util.pdfengine.StampBox
import com.scanwhirl.app.util.pdfengine.StampCheck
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
    private val fontBytes: ByteArray? by lazy { loadBundledFont() }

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
        val stamp = DigitalStamp(engine, scratch, fontBytes)
        val staged = File.createTempFile("overlay-", ".pdf", scratch)
        try {
            refuseUnsupported(engine.inspect(source.pdfFile), redaction = false)
            val sourceText = readSourceText(engine, source.pdfFile)
            val receipt = stamp.overlay(source.pdfFile, pages, staged)
            if (!receipt.verified) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The overlay receipt is incomplete"
                )
            }
            val reopen = reopen(
                engine, staged, sourceText, pages.map { it.pageIndex }.toSet(), redaction = false
            )
            if (!reopen.textMatches) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The re-opened overlay did not keep the original text"
                )
            }
            beforePublishProbe?.invoke(staged)
            currentCoroutineContext().ensureActive()
            requireFresh(session)
            currentCoroutineContext().ensureActive()
            val refs = pageRefs(reopen.pages, emptySet())
            val context = currentCoroutineContext()
            val document = publishPrepared(
                staged, source, suggestedName, refs, "overlay", receipt.pdfSha256,
                cancelCheck = { !context.isActive || Thread.currentThread().isInterrupted }
            )
            val purged = purgeDerived(document.id)
            DigitalStampResult(
                document = document,
                overlay = receipt,
                redaction = null,
                checks = receipt.checks,
                reopenedInEngine = true,
                derivedDataPurged = purged
            )
        } finally {
            stamp.close()
            engine.close()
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
        val stamp = DigitalStamp(engine, scratch, fontBytes)
        val staged = File.createTempFile("redact-", ".pdf", scratch)
        try {
            val inspection = engine.inspect(source.pdfFile)
            refuseUnsupported(inspection, redaction = true)
            val effective = boxes.mapValues { (_, value) -> value.distinct() }
                .filterValues { it.isNotEmpty() }
            if (effective.isEmpty()) throw DigitalStampException(
                DigitalStampException.Reason.UNSUPPORTED, "Draw a box over something private"
            )
            val sourceText = readSourceText(engine, source.pdfFile)
            val redacted = effective.keys.sorted()
            val secrets = secretsFor(sourceText, redacted)
            val receipt = stamp.redact(source.pdfFile, effective, staged, secrets)
            if (!receipt.verified) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The redaction receipt is incomplete"
                )
            }
            if (receipt.redactedPages.toSet() != redacted.toSet()) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The redacted page set changed"
                )
            }
            val reopen = reopen(engine, staged, sourceText, redacted.toSet(), redaction = true)
            if (!reopen.textMatches) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The re-opened redaction leaked text or changed an untouched page"
                )
            }
            beforePublishProbe?.invoke(staged)
            currentCoroutineContext().ensureActive()
            requireFresh(session)
            currentCoroutineContext().ensureActive()
            val refs = pageRefs(reopen.pages, redacted.toSet())
            val context = currentCoroutineContext()
            val document = publishPrepared(
                staged, source, suggestedName, refs, "redact", receipt.pdfSha256,
                cancelCheck = { !context.isActive || Thread.currentThread().isInterrupted }
            )
            var purged = false
            try {
                afterPublishProbe?.invoke(document)
            } finally {
                purged = purgeDerived(document.id)
            }
            return@withContext DigitalStampResult(
                document = document,
                overlay = null,
                redaction = receipt,
                checks = receipt.checks +
                    StampCheck("derived-index-purged", purged, "the redacted index was not purged"),
                reopenedInEngine = true,
                derivedDataPurged = purged
            )
        } finally {
            stamp.close()
            engine.close()
            staged.delete()
        }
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

    private fun readSourceText(engine: DigitalPdfEngine, source: File): List<String> {
        val handle = engine.open(source)
        return try {
            engine.extractText(handle).map { it.text }
        } finally {
            handle.close()
        }
    }

    /**
     * A redacted page is rebuilt as an image; its old text must not survive in any object.
     * Lines unique to the redacted pages are the candidate secrets. A line that also exists
     * on an untouched page is legitimately kept there, so it is not a candidate.
     */
    private fun secretsFor(sourceText: List<String>, redacted: List<Int>): List<String> {
        val kept = sourceText.filterIndexed { index, _ -> index !in redacted }
            .joinToString("\n") { it }
        return redacted.asSequence()
            .flatMap { sourceText.getOrNull(it).orEmpty().lineSequence() }
            .map { it.trim() }
            .filter { it.length >= 6 && !kept.contains(it) }
            .distinct()
            .take(128)
            .toList()
    }

    private class Reopen(val pages: List<PdfPageInfo>, val textMatches: Boolean)

    private fun reopen(
        engine: DigitalPdfEngine,
        staged: File,
        sourceText: List<String>,
        changedPages: Set<Int>,
        redaction: Boolean
    ): Reopen {
        val handle: DigitalPdfHandle = engine.open(staged)
        return try {
            val inspection = engine.inspect(staged)
            val pages = engine.inspectPages(handle)
            if (inspection.pageCount != pages.size) {
                throw DigitalStampException(
                    DigitalStampException.Reason.VERIFICATION_FAILED,
                    "The reopened page count changed"
                )
            }
            val texts = engine.extractText(handle).map { it.text }
            var matches = texts.size == pages.size && sourceText.size == pages.size
            if (matches) {
                texts.forEachIndexed { index, text ->
                    val before = normalize(sourceText[index])
                    val after = normalize(text)
                    if (redaction && index in changedPages) {
                        if (after.isNotEmpty()) matches = false
                    } else if (index in changedPages) {
                        if (!after.contains(before)) matches = false
                    } else if (after != before) {
                        matches = false
                    }
                }
            }
            Reopen(pages, matches)
        } finally {
            handle.close()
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

    // The licensed Manrope TTF lives in res/font (the design system owns it); reading its
    // bytes to embed them in the stamp is intentional. Lint's ResourceType check expects
    // openRawResource() only for res/raw, so this single call is suppressed with the reason.
    @android.annotation.SuppressLint("ResourceType")
    private fun loadBundledFont(): ByteArray? = try {
        appContext.resources.openRawResource(com.scanwhirl.app.R.font.manrope_regular)
            .use { it.readBytes() }
    } catch (_: Exception) {
        null
    }
}
