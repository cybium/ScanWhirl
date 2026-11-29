package com.scanwhirl.app.store

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.ExportNames
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.Sha256
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The one fail-closed authority for every document that leaves the app.
 *
 * A route calls [authorize] with the document snapshot it is about to export and the
 * revision that snapshot was bound to. An [Decision.Allowed] carries byte identity
 * (path, size, SHA-256, encryption proof) captured at authorization time; the handoff
 * must verify the copied bytes against that proof. Anything unknown is a refusal.
 *
 * The gate deliberately has no Android Context parameter: the app roots are derived
 * from the document's own canonical path, so the same rules apply to repository
 * documents, Vault paths, share/preview scratch and tests.
 */
object ExportAuthorization {

    /** Where the bytes are going. Only whole-PDF routes may carry a protected document. */
    enum class Route(internal val wholePdf: Boolean) {
        SHARE(true),
        OPEN_WITH(true),
        MULTI_SHARE(true),
        BATCH_SHARE(true),
        ZIP_EXPORT(true),
        AUTO_EXPORT(true),
        PRINT(true),
        SAVE_COPY(true),
        PREVIEW(true),
        SELECTED_PAGES(false),
        OCR_TEXT(false),
        CLIPBOARD(false),
        EXPORT_DERIVED(false)
    }

    /** A typed refusal. The strings are user-facing; the names are stable for tests. */
    enum class Refusal(@StringRes val messageRes: Int) {
        LOCKED(R.string.sharegate_refused_locked),
        VAULTED(R.string.sharegate_refused_vaulted),
        PENDING(R.string.sharegate_refused_pending),
        NEEDS_REPAIR(R.string.sharegate_refused_needs_repair),
        UNKNOWN_PASSWORD(R.string.sharegate_refused_unknown_password),
        UNREADABLE(R.string.sharegate_refused_unreadable),
        STALE_REVISION(R.string.sharegate_refused_stale),
        UNVERIFIABLE(R.string.sharegate_refused_unverifiable),
        NO_CONTENT(R.string.sharegate_refused_no_content)
    }

    sealed class Decision {
        data class Allowed(val proof: Proof) : Decision()
        data class Refused(
            val reason: Refusal,
            val route: Route,
            val docId: String? = null
        ) : Decision()
    }

    /** Exactly what was proven about the bytes that may leave. */
    sealed class Proof {
        abstract val docId: String?
        abstract val revision: Long

        data class Pdf(
            override val docId: String?,
            override val revision: Long,
            val file: File,
            val displayName: String,
            val sha256: String,
            val size: Long,
            val encrypted: Boolean
        ) : Proof()

        data class Images(
            override val docId: String?,
            override val revision: Long,
            val pages: List<Page>
        ) : Proof()

        data class Page(val file: File, val sha256: String, val size: Long)

        data class Text(
            override val docId: String?,
            override val revision: Long,
            val route: Route
        ) : Proof()

        data class Bytes(
            override val docId: String?,
            override val revision: Long,
            val file: File,
            val displayName: String,
            val sha256: String,
            val size: Long
        ) : Proof()
    }

    /** A verified (file, outgoing name, byte identity) entry for multi-file handoffs. */
    data class Item(
        val file: File,
        val displayName: String,
        val sha256: String,
        val size: Long
    )

    class RefusedException(val decision: Decision.Refused, message: String) : IOException(message)

    private const val MAX_PROOF_BYTES = 128L * 1024 * 1024
    private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,96}")
    private val SHA = Regex("[0-9a-f]{64}")

    // ------------------------------------------------------------------
    // Public gate
    // ------------------------------------------------------------------

    /**
     * The single authorization call. [revision] must be the revision of the screen's
     * snapshot; a changed document is refused instead of exporting bytes the user did
     * not see. [pages] is required for [Route.SELECTED_PAGES] and optional for page
     * fallbacks. It never throws: every failure is a [Decision.Refused].
     */
    fun authorize(
        doc: ScanDocument,
        revision: Long,
        route: Route,
        pages: List<File>? = null
    ): Decision = try {
        authorizeInner(doc, revision, route, pages, verifyBytes = true)
    } catch (_: Exception) {
        refused(Refusal.UNVERIFIABLE, route, doc.id)
    }

    /**
     * State-only check for a click path. It never hashes document bytes: the full
     * [authorize] runs on IO at the handoff. A null result means "no cheap refusal".
     */
    fun quickRefusal(
        doc: ScanDocument,
        revision: Long,
        route: Route,
        pages: List<File>? = null
    ): Decision.Refused? {
        // Scratch documents have no Library state to check cheaply; the full
        // authorization at the handoff still hashes and validates their bytes.
        if (isScratchDocument(doc)) return null
        return try {
            (authorizeInner(doc, revision, route, pages, verifyBytes = false) as? Decision.Refused)
        } catch (_: Exception) {
            refused(Refusal.UNVERIFIABLE, route, doc.id)
        }
    }

    /**
     * Scratch files (tool results, share copies, exports) have no Library state. They
     * still need an owned, canonical, stable, non-Vault path and a byte proof. A file
     * inside a Library document folder is refused: it must go through [authorize].
     */
    fun authorizeFile(file: File, route: Route): Decision = try {
        val decision = fileProof(file, route, docId = null, revision = 0L, verifyBytes = true)
        if (decision == null) refused(Refusal.UNVERIFIABLE, route, null) else Decision.Allowed(decision)
    } catch (_: Exception) {
        refused(Refusal.UNVERIFIABLE, route, null)
    }

    fun quickFileRefusal(file: File, route: Route): Decision.Refused? = try {
        val decision = fileProof(file, route, docId = null, revision = 0L, verifyBytes = false)
        if (decision == null) refused(Refusal.UNVERIFIABLE, route, null) else null
    } catch (_: Exception) {
        refused(Refusal.UNVERIFIABLE, route, null)
    }

    /** A tool/test scratch document under cache, with no Library state to authorize. */
    fun isScratchDocument(doc: ScanDocument): Boolean {
        if (doc.isLocked || doc.isVaulted || !doc.pdfFile.isFile || doc.pdfFile.length() <= 0L) return false
        val dir = doc.pdfFile.parentFile ?: return false
        val root = appRootOf(canonical(dir) ?: return false) ?: return false
        return under(dir, File(root, "cache"))
    }

    /** Toast + boolean form for UI call sites: exactly one line at the tap. */
    fun guard(context: Context, doc: ScanDocument, route: Route, pages: List<File>? = null): Boolean =
        quickRefusal(doc, doc.revision, route, pages)?.let { refusal ->
            Toast.makeText(context, context.getString(refusal.reason.messageRes), Toast.LENGTH_LONG).show()
            false
        } ?: true

    /** A group is all-or-nothing: one refusal refuses the whole share/export. */
    fun guard(context: Context, docs: List<ScanDocument>, route: Route): Boolean {
        for (doc in docs) if (!guard(context, doc, route)) return false
        return true
    }

    fun guardFile(context: Context, file: File, route: Route): Boolean =
        quickFileRefusal(file, route)?.let { refusal ->
            Toast.makeText(context, context.getString(refusal.reason.messageRes), Toast.LENGTH_LONG).show()
            false
        } ?: true

    fun message(context: Context, refusal: Refusal): String = context.getString(refusal.messageRes)

    /** Localized throw for repository/tool exports that cannot show a Toast themselves. */
    fun require(
        context: Context,
        doc: ScanDocument,
        revision: Long,
        route: Route,
        pages: List<File>? = null
    ) {
        val decision = authorize(doc, revision, route, pages)
        if (decision is Decision.Refused) {
            throw RefusedException(decision, context.getString(decision.reason.messageRes))
        }
    }

    /** Authorized whole-PDF entries for a multi-file handoff; one refusal throws. */
    fun documentItems(docs: List<ScanDocument>, route: Route): List<Item> = docs
        .filter { it.pdfFile.isFile }
        .map { doc ->
            val decision = authorize(doc, doc.revision, route)
            val proof = (decision as? Decision.Allowed)?.proof
            val displayName = ExportNames.fileName(doc.name, "pdf", "scan")
            when (proof) {
                is Proof.Pdf -> Item(proof.file, displayName, proof.sha256, proof.size)
                is Proof.Bytes -> Item(proof.file, displayName, proof.sha256, proof.size)
                else -> {
                    // A synthetic/tool scratch document has no Library state. If the
                    // document gate had nothing to prove, its owned scratch bytes may
                    // still be the result the user is sharing. Library PDFs never pass
                    // authorizeFile (isLibraryPdf refuses them).
                    val scratch = authorizeFile(doc.pdfFile, route)
                    val bytes = (scratch as? Decision.Allowed)?.proof as? Proof.Bytes
                    if (bytes != null) {
                        Item(bytes.file, displayName, bytes.sha256, bytes.size)
                    } else {
                        throw RefusedException(
                            (decision as? Decision.Refused)
                                ?: refused(Refusal.NO_CONTENT, route, doc.id),
                            route.name
                        )
                    }
                }
            }
        }

    /** Authorized scratch entries for a multi-file handoff; one refusal throws. */
    fun fileItems(files: List<File>, route: Route): List<Item> = files
        .filter { it.isFile }
        .map { file ->
            when (val decision = authorizeFile(file, route)) {
                is Decision.Allowed -> {
                    val proof = decision.proof as Proof.Bytes
                    Item(proof.file, proof.displayName, proof.sha256, proof.size)
                }
                is Decision.Refused -> throw RefusedException(decision, route.name)
            }
        }

    /** Dry check used by previews/tests; never returns bytes. */
    fun isEncryptedPdf(file: File): Boolean = PdfEncryptionProof.verify(file)

    // ------------------------------------------------------------------
    // Core rules
    // ------------------------------------------------------------------

    private fun authorizeInner(
        doc: ScanDocument,
        revision: Long,
        route: Route,
        pages: List<File>?,
        verifyBytes: Boolean
    ): Decision {
        val id = doc.id
        if (!SAFE_ID.matches(id)) return refused(Refusal.UNREADABLE, route, id)
        val dir = doc.pdfFile.parentFile ?: return refused(Refusal.UNREADABLE, route, id)
        val canonicalDir = canonical(dir) ?: return refused(Refusal.UNVERIFIABLE, route, id)
        // R2: compare canonical identity on both sides. A device whose app root is reached through
        // a symlinked mount (/data/user/0 -> /data/data) is the same directory, not foreign bytes.
        // Every later root, published-folder and byte check is unchanged.
        if (canonicalDir != canonical(dir.absoluteFile)) return refused(Refusal.UNVERIFIABLE, route, id)
        val root = appRootOf(canonicalDir) ?: return refused(Refusal.UNVERIFIABLE, route, id)
        val filesDir = File(root, "files")
        val cacheDir = File(root, "cache")
        if (!under(canonicalDir, filesDir) && !under(canonicalDir, cacheDir)) {
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        if (isPrivateScratch(canonicalDir)) return refused(Refusal.VAULTED, route, id)
        if (doc.isVaulted) return refused(Refusal.VAULTED, route, id)

        // A Vault entry is not Library authority, even when a stale binder still holds a
        // plaintext folder with the same id.
        if (File(filesDir, "vault2/$id").exists() ||
            File(filesDir, ".vault_pending_purge/$id").exists()
        ) {
            return refused(Refusal.VAULTED, route, id)
        }
        if (!under(canonicalDir, cacheDir) && hasPendingProtection(filesDir, id)) {
            return refused(Refusal.PENDING, route, id)
        }

        val rasterRepo = File(filesDir, "documents/$id")
        val digitalRepo = File(filesDir, "digital_documents_v1/$id")
        val publishedRaster = rasterRepo.isDirectory && File(rasterRepo, "meta.txt").isFile
        val publishedDigital = digitalRepo.isDirectory && File(digitalRepo, "meta.txt").isFile
        val digital = doc.contentKind == ContentKind.DIGITAL || publishedDigital

        if (publishedRaster && !publishedDigital && canonicalDir != canonical(rasterRepo)) {
            // A stale binder pointing at a cache preview is not the Library document.
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        if (publishedDigital && canonicalDir != canonical(digitalRepo)) {
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        if (publishedRaster && SaveFormat.isIncomplete(rasterRepo)) {
            return refused(Refusal.PENDING, route, id)
        }
        if (publishedRaster && File(rasterRepo, ImportDiscardStore.MARKER).exists()) {
            return refused(Refusal.PENDING, route, id)
        }

        if (digital) {
            return authorizeDigital(doc, revision, route, digitalRepo, publishedDigital, verifyBytes)
        }

        val hasPdfFile = doc.pdfFile.isFile && doc.pdfFile.length() > 0L
        // A synthetic/tool scratch document lives under cache and is not Library
        // authority. It still needs an owned, stable byte proof, but it is not held to
        // the raster PDF trailer contract (tool outputs and tests legitimately carry
        // other bytes). Library documents never take this branch.
        if (!publishedRaster && !publishedDigital && under(canonicalDir, cacheDir) &&
            hasPdfFile && !doc.isLocked && route.wholePdf
        ) {
            val current = currentRevision(canonicalDir, digital = false)
            if (!revisionMatches(doc, revision, current, published = false)) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            val proof = fileProof(doc.pdfFile, route, id, current, verifyBytes)
                ?: return refused(Refusal.UNVERIFIABLE, route, id)
            if (currentRevision(canonicalDir, digital = false) != current) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            return Decision.Allowed(proof)
        }

        val state = try {
            PdfProtection.state(canonicalDir)
        } catch (_: Exception) {
            return refused(Refusal.UNREADABLE, route, id)
        }
        val hasPdf = doc.pdfFile.isFile && doc.pdfFile.length() > 0L

        if (doc.isLocked && state == PdfProtection.State.NONE) {
            // A stale lock flag beside a plain PDF: exporting it would leak plaintext.
            return refused(Refusal.NEEDS_REPAIR, route, id)
        }
        val readablePages = doc.pageFiles.any { it.isFile && it.length() > 0L }
        when (state) {
            PdfProtection.State.NEEDS_REPAIR -> return refused(Refusal.NEEDS_REPAIR, route, id)
            PdfProtection.State.UNKNOWN_PASSWORD -> return refused(Refusal.UNKNOWN_PASSWORD, route, id)
            PdfProtection.State.LOCKED, PdfProtection.State.NONE -> Unit
            PdfProtection.State.UNREADABLE -> if (!hasPdf && !readablePages) {
                return refused(Refusal.UNREADABLE, route, id)
            }
        }

        val protected = state == PdfProtection.State.LOCKED || doc.isLocked

        // Text and page routes can never carry a protected document: their bytes are
        // plaintext by construction.
        if (!route.wholePdf && protected) return refused(Refusal.LOCKED, route, id)

        if (route == Route.SELECTED_PAGES || route == Route.EXPORT_DERIVED) {
            if (state == PdfProtection.State.UNREADABLE && doc.pageFiles.isEmpty()) {
                return refused(Refusal.UNREADABLE, route, id)
            }
            val chosen = if (route == Route.SELECTED_PAGES) {
                pages ?: doc.pageFiles
            } else {
                doc.pageFiles
            }
            val current = currentRevision(canonicalDir, digital = false)
            if (!revisionMatches(doc, revision, current, publishedRaster)) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            return authorizePages(doc, route, chosen, canonicalDir, filesDir, current, verifyBytes)
        }

        if (route == Route.OCR_TEXT || route == Route.CLIPBOARD) {
            val current = currentRevision(canonicalDir, digital = false)
            if (!revisionMatches(doc, revision, current, publishedRaster)) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            return Decision.Allowed(Proof.Text(id, current, route))
        }

        // Whole-PDF routes.
        if (protected) {
            if (!hasPdf) return refused(Refusal.UNREADABLE, route, id)
            val current = currentRevision(canonicalDir, digital = false)
            if (!revisionMatches(doc, revision, current, publishedRaster)) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            val proof = pdfProof(doc, canonicalDir, current, requireEncrypted = true, verifyBytes)
                ?: return refused(Refusal.UNVERIFIABLE, route, id)
            if (!proof.encrypted) return refused(Refusal.UNVERIFIABLE, route, id)
            if (currentRevision(canonicalDir, digital = false) != current) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            return Decision.Allowed(proof)
        }

        if (hasPdf) {
            if (state == PdfProtection.State.UNREADABLE) return refused(Refusal.UNREADABLE, route, id)
            val current = currentRevision(canonicalDir, digital = false)
            if (!revisionMatches(doc, revision, current, publishedRaster)) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            val proof = pdfProof(doc, canonicalDir, current, requireEncrypted = false, verifyBytes)
                ?: return refused(Refusal.UNVERIFIABLE, route, id)
            if (proof.encrypted) return refused(Refusal.UNKNOWN_PASSWORD, route, id)
            if (currentRevision(canonicalDir, digital = false) != current) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            return Decision.Allowed(proof)
        }

        // Only the single Share route keeps the historical page fallback. A protected
        // document never reaches here (refused above), and every other route needs a PDF.
        if (route == Route.SHARE && doc.pageFiles.isNotEmpty()) {
            val current = currentRevision(canonicalDir, digital = false)
            if (!revisionMatches(doc, revision, current, publishedRaster)) {
                return refused(Refusal.STALE_REVISION, route, id)
            }
            return authorizePages(doc, route, doc.pageFiles, canonicalDir, filesDir, current, verifyBytes)
        }
        return refused(Refusal.NO_CONTENT, route, id)
    }

    private fun authorizeDigital(
        doc: ScanDocument,
        revision: Long,
        route: Route,
        digitalRepo: File,
        published: Boolean,
        verifyBytes: Boolean
    ): Decision {
        val id = doc.id
        if (!route.wholePdf) return refused(Refusal.NO_CONTENT, route, id)
        val pdf = doc.pdfFile
        if (!pdf.isFile || pdf.length() !in 1..DigitalStorage.MAX_PDF_BYTES) {
            return refused(Refusal.UNREADABLE, route, id)
        }
        val recorded = doc.contentSha256
        if (recorded == null || !SHA.matches(recorded) || doc.contentGeneration.isNullOrBlank()) {
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        if (published && canonical(digitalRepo) != canonical(pdf.parentFile)) {
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        // Digital protection/Vault authority is not in this merge. A protection marker
        // means the bytes cannot be proven safe here, so nothing is exported.
        if (File(pdf.parentFile, PdfProtection.LOCK_FILE).exists()) {
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        if (!hasPdfHeader(pdf)) return refused(Refusal.UNREADABLE, route, id)
        val current = currentRevision(pdf.parentFile!!, digital = true)
        if (!revisionMatches(doc, revision, current, published)) {
            return refused(Refusal.STALE_REVISION, route, id)
        }
        val hash = if (verifyBytes) {
            stableHash(pdf) ?: return refused(Refusal.UNVERIFIABLE, route, id)
        } else {
            ""
        }
        if (verifyBytes && !hash.equals(recorded, ignoreCase = true)) {
            return refused(Refusal.UNVERIFIABLE, route, id)
        }
        if (currentRevision(pdf.parentFile!!, digital = true) != current) {
            return refused(Refusal.STALE_REVISION, route, id)
        }
        return Decision.Allowed(
            Proof.Pdf(id, current, pdf, doc.name, hash, pdf.length(), encrypted = false)
        )
    }

    private fun authorizePages(
        doc: ScanDocument,
        route: Route,
        pages: List<File>,
        docDir: File,
        filesDir: File,
        revision: Long,
        verifyBytes: Boolean
    ): Decision {
        val id = doc.id
        val chosen = pages.distinctBy { runCatching { it.canonicalFile }.getOrNull()?.path ?: it.path }
        if (chosen.isEmpty()) return refused(Refusal.NO_CONTENT, route, id)
        val drafts = File(filesDir, "drafts/$id")
        val proofs = ArrayList<Proof.Page>(chosen.size)
        for (page in chosen) {
            val canonical = canonical(page) ?: return refused(Refusal.UNVERIFIABLE, route, id)
            // R2: the page is identified by its canonical target; the app root itself may be a
            // symlinked mount. The later under-doc-dir / page-bytes checks still refuse aliases.
            if (canonical != canonical(page.absoluteFile)) return refused(Refusal.UNVERIFIABLE, route, id)
            if (!under(canonical, docDir) && !under(canonical, drafts)) {
                return refused(Refusal.UNVERIFIABLE, route, id)
            }
            if (!page.isFile || page.length() == 0L) return refused(Refusal.UNREADABLE, route, id)
            if (!isPageImage(page)) return refused(Refusal.UNVERIFIABLE, route, id)
            val hash = if (verifyBytes) {
                stableHash(page) ?: return refused(Refusal.UNVERIFIABLE, route, id)
            } else {
                ""
            }
            if (page.length() != canonical.length()) return refused(Refusal.UNVERIFIABLE, route, id)
            proofs += Proof.Page(page, hash, page.length())
        }
        if (currentRevision(docDir, digital = false) != revision) {
            return refused(Refusal.STALE_REVISION, route, id)
        }
        return Decision.Allowed(Proof.Images(id, revision, proofs))
    }

    private fun pdfProof(
        doc: ScanDocument,
        dir: File,
        revision: Long,
        requireEncrypted: Boolean,
        verifyBytes: Boolean
    ): Proof.Pdf? {
        val pdf = doc.pdfFile
        if (!pdf.isFile || pdf.length() !in 1..MAX_PROOF_BYTES) return null
        if (!hasPdfHeader(pdf)) return null
        val encrypted = PdfProtection.isEncrypted(pdf)
        if (requireEncrypted) {
            if (encrypted != true) return null
            if (verifyBytes && !PdfEncryptionProof.verify(pdf)) return null
        } else {
            if (encrypted == null) return null
            if (encrypted) return null
        }
        val sizeBefore = pdf.length()
        val modifiedBefore = pdf.lastModified()
        val hash = if (verifyBytes) {
            stableHash(pdf) ?: return null
        } else {
            ""
        }
        if (pdf.length() != sizeBefore || pdf.lastModified() != modifiedBefore) return null
        return Proof.Pdf(
            docId = doc.id,
            revision = revision,
            file = pdf,
            displayName = doc.name,
            sha256 = hash,
            size = sizeBefore,
            encrypted = requireEncrypted
        )
    }

    private fun fileProof(
        file: File,
        route: Route,
        docId: String?,
        revision: Long,
        verifyBytes: Boolean
    ): Proof.Bytes? {
        val canonical = canonical(file) ?: return null
        // R2: same canonical-identity rule as the document gate; root and Library-file checks
        // below still refuse a file that resolves outside the app's own scratch space.
        if (canonical != canonical(file.absoluteFile)) return null
        val root = appRootOf(canonical) ?: return null
        val filesDir = File(root, "files")
        val cacheDir = File(root, "cache")
        if (!under(canonical, filesDir) && !under(canonical, cacheDir)) return null
        if (isPrivateScratch(canonical)) return null
        if (isLibraryFile(canonical, filesDir)) return null
        if (file.name.startsWith("preview_") || file.name.startsWith("decrypted-") ||
            file.name.endsWith(".fp")
        ) {
            return null
        }
        if (!file.isFile || file.length() !in 1..MAX_PROOF_BYTES) return null
        val size = file.length()
        val modified = file.lastModified()
        val hash = if (verifyBytes) {
            stableHash(file) ?: return null
        } else {
            ""
        }
        if (file.length() != size || file.lastModified() != modified) return null
        return Proof.Bytes(docId, revision, file, file.name, hash, size)
    }

    private fun revisionMatches(
        doc: ScanDocument,
        supplied: Long,
        current: Long,
        published: Boolean
    ): Boolean {
        if (published && supplied <= 0L) return false
        if (supplied > 0L && supplied != current) return false
        if (doc.revision > 0L && doc.revision != current) return false
        return true
    }

    private fun currentRevision(dir: File, digital: Boolean): Long {
        val names = if (digital) {
            setOf("meta.txt", PdfProtection.PDF_FILE, "pages.v1")
        } else {
            setOf(
                "meta.txt",
                PdfProtection.PDF_FILE,
                PdfProtection.LOCK_FILE,
                "vault.flag"
            )
        }
        val files = dir.listFiles().orEmpty().filter { file ->
            file.isFile && (file.name in names || (!digital &&
                (file.extension.equals("jpg", true) || file.extension.equals("jpeg", true))))
        }
        return files.maxOfOrNull { it.lastModified() } ?: 0L
    }

    private fun stableHash(file: File): String? {
        val size = file.length()
        if (size !in 1..MAX_PROOF_BYTES) return null
        val modified = file.lastModified()
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_PROOF_BYTES) return null
                    digest.update(buffer, 0, read)
                }
            }
            if (total != size || file.length() != size || file.lastModified() != modified) {
                null
            } else {
                digest.digest().joinToString("") { "%02x".format(it) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun hasPdfHeader(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 8) return false
            val head = ByteArray(5)
            raf.readFully(head)
            String(head, Charsets.ISO_8859_1) == "%PDF-"
        }
    } catch (_: Exception) {
        false
    }

    private fun isPageImage(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 8) return false
            val head = ByteArray(8)
            raf.readFully(head)
            val jpeg = head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()
            val png = head[0] == 0x89.toByte() && head[1] == 0x50.toByte() &&
                head[2] == 0x4E.toByte() && head[3] == 0x47.toByte()
            jpeg || png
        }
    } catch (_: Exception) {
        false
    }

    /** Any private Vault/decrypted/preview path is never a Library source. */
    private fun isPrivateScratch(dir: File): Boolean {
        var node: File? = dir
        while (node != null) {
            when (node.name) {
                "vault_open", "vault_verify", "vault2", ".vault_pending_purge" -> return true
            }
            node = node.parentFile
        }
        return dir.name.startsWith("decrypted-")
    }

    /**
     * Any member of a Library document directory (PDF, page JPEG, manifest, OCR file)
     * must go through the document gate with its revision. A bare file proof has no
     * right to hand out a page of a locked document.
     */
    private fun isLibraryFile(file: File, filesDir: File): Boolean {
        val documents = File(filesDir, "documents")
        val digital = File(filesDir, "digital_documents_v1")
        return (under(file, documents) &&
            file.parentFile?.parentFile?.canonicalFile == documents.canonicalFile) ||
            (under(file, digital) &&
                file.parentFile?.parentFile?.canonicalFile == digital.canonicalFile)
    }

    private fun hasPendingProtection(filesDir: File, id: String): Boolean {
        val staging = File(filesDir, OpStaging.DIR)
        val dirs = staging.listFiles { file -> file.isDirectory } ?: return false
        for (dir in dirs) {
            for (marker in listOf(".unlock", ".password-swap")) {
                val file = File(dir, marker)
                if (!file.isFile || file.length() !in 1..4096) continue
                val text = try {
                    file.readText()
                } catch (_: Exception) {
                    // An unreadable marker is an unknown operation, never permission.
                    return true
                }
                if (text.lineSequence().any { it.trim() == "id=$id" }) return true
            }
            // Protect stages plain.pdf + enc.pdf. Only refuse when this staging folder
            // names the document being exported; an unrelated protect must not block.
            val marker = File(dir, ".doc-id")
            if (marker.isFile && marker.length() in 1..256) {
                val owner = try {
                    marker.readText().trim()
                } catch (_: Exception) {
                    return true
                }
                if (owner == id) return true
            }
        }
        return false
    }

    private fun appRootOf(path: File): File? {
        var node: File? = path
        while (node != null) {
            if (node.name == "files" || node.name == "cache") {
                return canonical(node.parentFile ?: return null)
            }
            node = node.parentFile
        }
        return null
    }

    private fun canonical(file: File): File? =
        try { file.canonicalFile } catch (_: Exception) { null }

    private fun under(file: File, root: File): Boolean {
        val canonicalFile = canonical(file) ?: return false
        val canonicalRoot = canonical(root) ?: return false
        return canonicalFile.path.startsWith(canonicalRoot.path + File.separator)
    }

    private fun refused(reason: Refusal, route: Route, docId: String?): Decision.Refused =
        Decision.Refused(reason, route, docId)

    private fun allow(context: Context, decision: Decision): Boolean = when (decision) {
        is Decision.Allowed -> true
        is Decision.Refused -> {
            Toast.makeText(context, context.getString(decision.reason.messageRes), Toast.LENGTH_LONG).show()
            false
        }
    }
}

/**
 * Structural proof that a PDF's effective trailer resolves to a complete V5/R6 AESV3
 * standard-security dictionary. `/Encrypt` in a tail string is not enough: the xref must
 * index the referenced object, and the dictionary must carry the full AES-256 key ens.
 *
 * This is deliberately independent of PdfProtection's 4 KiB trailer check. It cannot
 * decrypt streams without the user's password; it proves the encryption envelope the
 * generator wrote is complete and internally consistent before any bytes leave.
 */
internal object PdfEncryptionProof {

    private val STARTXREF = Regex("startxref[ \\t]*\\r?\\n?(\\d{1,15})[ \\t]*\\r?\\n?%%EOF[\\x00\\t\\n\\f\\r ]*\\z")

    fun verify(file: File): Boolean {
        return try {
        if (!file.isFile || file.length() < 200) return false
        RandomAccessFile(file, "r").use { raf ->
            val length = raf.length()
            val head = ByteArray(5)
            raf.readFully(head)
            if (String(head, Charsets.ISO_8859_1) != "%PDF-") return false

            val tailLength = minOf(8192L, length).toInt()
            raf.seek(length - tailLength)
            val tail = ByteArray(tailLength)
            raf.readFully(tail)
            val tailText = String(tail, Charsets.ISO_8859_1)
            val start = STARTXREF.find(tailText) ?: return false
            val xrefOffset = start.groupValues[1].toLong()
            if (xrefOffset !in 1 until length) return false

            val trailerAt = tailText.lastIndexOf("trailer", start.range.first)
            if (trailerAt < 0) return false
            val trailer = tailText.substring(trailerAt, start.range.first)
            if (trailer.contains("/XRefStm") || trailer.contains("/Prev")) return false
            val size = Regex("/Size[ \\t]+(\\d+)").find(trailer)
                ?.groupValues?.get(1)?.toIntOrNull() ?: return false
            if (size !in 2..200_000) return false
            val root = Regex("/Root[ \\t]+(\\d+)[ \\t]+(\\d+)[ \\t]+R").find(trailer)
                ?: return false
            val encrypt = Regex("/Encrypt[ \\t]+(\\d+)[ \\t]+(\\d+)[ \\t]+R").find(trailer)
            val encryptNumber = encrypt?.groupValues?.get(1)?.toIntOrNull()
            val encryptGeneration = encrypt?.groupValues?.get(2)?.toIntOrNull()
            val encryptAt = trailer.indexOf("/Encrypt")
            if (encryptAt < 0) return false
            val rootNumber = root.groupValues[1].toIntOrNull() ?: return false
            if (rootNumber !in 1 until size) return false
            val id = Regex("/ID[ \\t]*\\[[ \\t]*<([0-9A-Fa-f]+)>[ \\t]*<([0-9A-Fa-f]+)>[ \\t]*]")
                .find(trailer) ?: return false
            if (id.groupValues[1].length < 16 || id.groupValues[2].length < 16) return false

            if (xrefOffset >= length) return false
            raf.seek(xrefOffset)
            val xrefLength = minOf((size.toLong() * 20L) + 128L, length - xrefOffset).toInt()
            if (xrefLength < 32) return false
            val xrefBytes = ByteArray(xrefLength)
            raf.readFully(xrefBytes)
            val xrefText = String(xrefBytes, Charsets.ISO_8859_1)
            val lines = xrefText.split('\n')
            if (lines.size < 3 || lines[0].trim() != "xref") return false
            val header = lines[1].trim().split(Regex("[ \\t]+"))
            if (header.size != 2 || header[0].toIntOrNull() != 0 ||
                header[1].toIntOrNull() != size
            ) {
                return false
            }
            var position = xrefText.indexOf('\n', xrefText.indexOf('\n') + 1) + 1
            val offsets = LongArray(size)
            val inUse = BooleanArray(size)
            for (index in 0 until size) {
                if (position < 0 || position + 20 > xrefText.length) return false
                val entry = xrefText.substring(position, position + 20).trimEnd()
                position += 20
                val match = Regex("(\\d{10})[ \\t](\\d{5})[ \\t]([nf])").find(entry) ?: return false
                val offset = match.groupValues[1].toLong()
                val generation = match.groupValues[2].toInt()
                val live = match.groupValues[3] == "n"
                if (live) {
                    if (index == 0 || generation == 65535) return false
                    if (offset !in 1 until xrefOffset) return false
                    offsets[index] = offset
                    inUse[index] = true
                } else if (index == 0 && generation != 65535) {
                    return false
                }
            }
            val liveOffsets = offsets.withIndex().filter { it.value > 0 }.map { it.value }
            if (liveOffsets.toSet().size != liveOffsets.size) return false

            if (encryptNumber == null || encryptGeneration == null) {
                // Pre-1.3.0 wrote the RC4 handler inline in the trailer. A plain PDF with
                // a fake `/Encrypt` string has no complete V/R/O/U dictionary there.
                return legacyDictionary(trailer.substring(encryptAt))
            }
            if (encryptNumber !in 1 until size) return false
            if (!inUse[encryptNumber]) return false
            raf.seek(offsets[encryptNumber])
            val objectLength = minOf(4096L, length - offsets[encryptNumber]).toInt()
            if (objectLength < 32) return false
            val objectBytes = ByteArray(objectLength)
            raf.readFully(objectBytes)
            val obj = String(objectBytes, Charsets.ISO_8859_1)
            if (!obj.startsWith("$encryptNumber $encryptGeneration obj")) return false
            val end = obj.indexOf("endobj")
            if (end < 0) return false
            val dictionary = obj.substring(0, end)
            aesV3Dictionary(dictionary) || legacyDictionary(dictionary)
        }
    } catch (_: Exception) {
        false
    }
    }

    /** 1.3.0 AES-256 V5/R6, the format this app writes today. */
    private fun aesV3Dictionary(dictionary: String): Boolean {
        if (!dictionary.contains("/Filter /Standard")) return false
        if (!Regex("/V[ \\t]+5\\b").containsMatchIn(dictionary)) return false
        if (!Regex("/R[ \\t]+6\\b").containsMatchIn(dictionary)) return false
        if (!Regex("/Length[ \\t]+256\\b").containsMatchIn(dictionary)) return false
        if (!Regex("/CFM[ \\t]*/AESV3\\b").containsMatchIn(dictionary)) return false
        if (!Regex("/StmF[ \\t]*/StdCF\\b").containsMatchIn(dictionary)) return false
        if (!Regex("/StrF[ \\t]*/StdCF\\b").containsMatchIn(dictionary)) return false
        return hexLength(dictionary, "U") == 96 &&
            hexLength(dictionary, "O") == 96 &&
            hexLength(dictionary, "UE") == 64 &&
            hexLength(dictionary, "OE") == 64 &&
            hexLength(dictionary, "Perms") == 32
    }

    /**
     * Pre-1.3.0 RC4 standard-security handler. 1.2.x wrote `/V 2 /R 3 /Length 128`
     * with 32-byte `/O` and `/U` inline in the trailer; older readers also accept
     * V1/R2 and V4/R4. The dictionary must be complete; a fake `/Encrypt` token or
     * an empty `<< >>` is not an encryption envelope.
     */
    private fun legacyDictionary(dictionary: String): Boolean {
        if (!dictionary.contains("/Filter /Standard")) return false
        val version = Regex("/V[ \\t]+(\\d+)\\b").find(dictionary)?.groupValues?.get(1)?.toIntOrNull()
            ?: return false
        val revision = Regex("/R[ \\t]+(\\d+)\\b").find(dictionary)?.groupValues?.get(1)?.toIntOrNull()
            ?: return false
        val supported = when (version to revision) {
            1 to 2, 2 to 3, 4 to 4 -> true
            else -> false
        }
        if (!supported) return false
        val length = Regex("/Length[ \\t]+(\\d+)\\b").find(dictionary)
            ?.groupValues?.get(1)?.toIntOrNull() ?: return false
        if (length !in 40..256) return false
        if (hexLength(dictionary, "O") != 64 || hexLength(dictionary, "U") != 64) return false
        if (!Regex("/P[ \\t]+-?\\d+\\b").containsMatchIn(dictionary)) return false
        if (version == 4 && !Regex("/CFM[ \\t]*/(V2|AESV2)\\b").containsMatchIn(dictionary)) return false
        return true
    }

    private fun hexLength(dictionary: String, key: String): Int {
        val match = Regex("/$key[ \\t]*<([0-9A-Fa-f]*)>").find(dictionary) ?: return -1
        return match.groupValues[1].length
    }
}
