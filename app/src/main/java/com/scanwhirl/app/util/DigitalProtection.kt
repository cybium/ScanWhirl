package com.scanwhirl.app.util

import android.content.Context
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.pdf.engine.PdfEngineError
import com.scanwhirl.app.store.DigitalStorage
import com.scanwhirl.app.store.OpFaults
import com.scanwhirl.app.store.OpStaging
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle
import com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * W7b-7 digital protection: a digital document's canonical PDF is password protected with the
 * app's JCA writer ([PdfEncryptor]) and reader ([PdfDecryptor]); PDFBox only ever sees plain
 * bytes inside the W7b-1 adapter (production: the `:pdfengine` process).
 *
 * Invariant (the digital form of I3): `locked.meta` exists exactly when the authoritative
 * `scan.pdf` carries `/Encrypt`. A lock record without an encrypted canonical, an encrypted
 * canonical without a record, or a record that names different bytes is a damaged state and
 * every export refuses it. Nothing here ever rebuilds a PDF from previews or JPEGs.
 *
 * Each protection change is one transaction in private [OpStaging]:
 *   1. build and verify the new canonical (encrypt or decrypt, then prove the page count,
 *      geometry and per-page text digest through the adapter);
 *   2. write the durable pending record (old and new revision identities);
 *   3. write the lock record (protect/change) before the swap, so a crash can never leave an
 *      encrypted canonical that the app thinks is plain;
 *   4. rename the verified canonical over `scan.pdf` (the one destructive step);
 *   5. rewrite `pages.v1` and `meta.txt` to the new digest/generation;
 *   6. delete the pending record, then every plaintext preview cache.
 *
 * [recover] runs at startup (ScanRepository.recoverOperations) and finishes or rolls back a
 * transaction that died at any step, using only the bytes that survived: it never parses a PDF
 * and never needs the password.
 */
object DigitalProtection {

    /** Feature flag: digital protection writes. Off until the W7b-7 gate passes. */
    const val FLAG_PROTECT = "digital_protect"

    /** Feature flag: the digital Vault. Off until the W7b-7 gate passes. */
    const val FLAG_VAULT = "digital_vault"

    const val WRITE_BASE_FLAG = "digital_store_read"

    private const val PENDING_DIR = "digital_protect_v1"
    private const val LOCK_HEADER = "scanwhirl-digital-lock-v1"
    private const val PENDING_HEADER = "scanwhirl-digital-protection-v1"
    private const val LOCK_MAX_BYTES = 4096L
    private const val PENDING_MAX_BYTES = 4096L

    private val LOCK = Any()
    private val ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val SHA = Regex("[0-9a-f]{64}")
    private val UUID_RE = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    /**
     * Test seam: the adapter used by a protection transaction. Production binds the contained
     * `:pdfengine` service; tests use [com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine] so a
     * real parse, page walk and text extraction run without an emulator.
     */
    @Volatile
    internal var engineFactory: ((Context) -> DigitalPdfEngine)? = null

    /** A concurrent edit, Trash move or Vault add changed the document before the swap. */
    class StaleRevision(message: String) : IOException(message)

    /**
     * Test seam, called under the repository writer lock immediately before the compare-and-swap
     * recheck. Production leaves it null.
     */
    @Volatile
    internal var beforeSwapForTests: ((String) -> Unit)? = null

    /** Test seam: caps the protected output so the pre-rename size refusal can be proven. */
    @Volatile
    internal var maxProtectedBytesForTests: Long? = null

    internal fun resetForTests() {
        engineFactory = null
        beforeSwapForTests = null
        maxProtectedBytesForTests = null
    }

    /**
     * Rechecks the exact source revision under the repository writer lock, immediately before a
     * destructive swap, then runs [block] while still holding it. Unknown or changed bytes refuse.
     */
    private fun <T> swapUnderRepositoryLock(
        repo: ScanRepository,
        id: String,
        fromHash: String,
        fromGeneration: String?,
        fromLock: String?,
        block: () -> T
    ): T = repo.withImportDiscardLock {
            beforeSwapForTests?.invoke(id)
            val dir = repo.resolveDocDir(id) ?: throw StaleRevision("The document left the library")
            val pdf = File(dir, DigitalStorage.PDF)
            if (!pdf.isFile || runCatching { DigitalStorage.boundedHash(pdf) }.getOrNull() != fromHash) {
                throw StaleRevision("The document changed during protection")
            }
            if (fromGeneration != null) {
                val current = DigitalStorage.read(dir) ?: DigitalStorage.verify(dir)
                    ?: throw StaleRevision("The document changed during protection")
                if (current.contentGeneration != fromGeneration) throw StaleRevision("The document generation changed")
            }
            if (fromLock != null) {
                val record = readLock(lockFile(dir)) ?: throw StaleRevision("The lock record changed")
                if (record.lockId != fromLock) throw StaleRevision("The lock record changed")
            } else if (lockFile(dir).exists()) {
                throw StaleRevision("The document became protected")
            }
            block()
        }

    private fun engineFor(context: Context): DigitalPdfEngine =
        engineFactory?.invoke(context) ?: RemoteDigitalPdfEngine.create(context)

    private fun maxProtectedBytes(): Long =
        minOf(DigitalStorage.MAX_PDF_BYTES, maxProtectedBytesForTests ?: Long.MAX_VALUE)

    // ------------------------------------------------------------------
    // Flags and lock record
    // ------------------------------------------------------------------

    internal fun writesEnabled(context: Context, flag: String): Boolean {
        val prefs = context.getSharedPreferences("digital_capabilities", Context.MODE_PRIVATE)
        return prefs.getBoolean(WRITE_BASE_FLAG, false) && prefs.getBoolean(flag, false)
    }

    internal fun pendingDir(context: Context): File =
        File(context.filesDir.canonicalFile, PENDING_DIR)

    private fun pendingFile(context: Context, id: String): File = File(pendingDir(context), id)

    internal data class LockRecord(
        val id: String,
        val generation: String,
        val pdfSha256: String,
        val lockId: String
    )

    internal fun encodeLock(record: LockRecord): String = buildString {
        append(LOCK_HEADER).append('\n')
        append("id=").append(record.id).append('\n')
        append("generation=").append(record.generation).append('\n')
        append("pdf=").append(record.pdfSha256).append('\n')
        append("lock=").append(record.lockId).append('\n')
    }

    /** Bounded and exact: a torn or unknown record is UNREADABLE, never "assume protected". */
    internal fun readLock(file: File): LockRecord? {
        if (!DigitalStorage.owned(file) || !file.isFile || file.length() !in 1..LOCK_MAX_BYTES) return null
        val lines = runCatching { file.readLines() }.getOrNull() ?: return null
        if (lines.size != 5 || lines[0] != LOCK_HEADER) return null
        val values = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val eq = line.indexOf('=')
            if (eq <= 0 || values.put(line.substring(0, eq), line.substring(eq + 1)) != null) return null
        }
        val id = values["id"]?.takeIf { ID.matches(it) } ?: return null
        val generation = values["generation"]?.takeIf { UUID_RE.matches(it) } ?: return null
        val pdf = values["pdf"]?.takeIf { SHA.matches(it) } ?: return null
        val lockId = values["lock"]?.takeIf { UUID_RE.matches(it) } ?: return null
        return LockRecord(id, generation, pdf, lockId)
    }

    internal fun lockFile(dir: File): File = File(dir, DigitalStorage.LOCK)

    // ------------------------------------------------------------------
    // Reading the state
    // ------------------------------------------------------------------

    /**
     * The digital form of [PdfProtection.state]. The cheap read never parses the PDF; it binds
     * the lock record to the exact canonical bytes and the encryption trailer.
     */
    fun state(context: Context, repo: ScanRepository, id: String): PdfProtection.State {
        synchronized(LOCK) {
            // A pending record means a protection transaction is running or died mid-way.
            // While it exists the revision is fail-closed; startup recovery resolves it.
            if (pendingFile(context, id).isFile) return PdfProtection.State.UNREADABLE
            val dir = repo.resolveDocDir(id) ?: return PdfProtection.State.UNREADABLE
            val pdf = File(dir, DigitalStorage.PDF)
            if (!pdf.isFile) return PdfProtection.State.UNREADABLE
            val lock = lockFile(dir)
            val encrypted = PdfProtection.isEncrypted(pdf)
            if (lock.isFile) {
                val record = readLock(lock) ?: return PdfProtection.State.UNREADABLE
                if (record.id != id) return PdfProtection.State.UNREADABLE
                val hash = runCatching { DigitalStorage.boundedHash(pdf) }.getOrNull()
                    ?: return PdfProtection.State.UNREADABLE
                return when {
                    record.pdfSha256 != hash -> PdfProtection.State.NEEDS_REPAIR
                    encrypted != true -> PdfProtection.State.NEEDS_REPAIR
                    else -> PdfProtection.State.LOCKED
                }
            }
            return when (encrypted) {
                true -> PdfProtection.State.UNKNOWN_PASSWORD
                false -> PdfProtection.State.NONE
                null -> PdfProtection.State.UNREADABLE
            }
        }
    }

    /** True when this digital document carries a lock record (including a damaged one). */
    fun isLocked(repo: ScanRepository, id: String): Boolean =
        repo.resolveDocDir(id)?.let { lockFile(it).isFile } ?: false

    /**
     * The central S2 share guard every share route calls, including the ones outside the
     * protection UI. A digital document with a pending/failed protection transaction, a
     * mismatched lock record or an unknown encryption state is never shared — not even as
     * bytes that happen to be plaintext during the swap window.
     */
    fun shareAllowed(doc: ScanDocument): Boolean {
        if (doc.contentKind != ContentKind.DIGITAL) return true
        val dir = doc.pdfFile.parentFile ?: return false
        val filesDir = dir.parentFile?.parentFile ?: return false
        if (File(filesDir, "$PENDING_DIR/${doc.id}").isFile) return false
        val lock = lockFile(dir)
        val encrypted = PdfProtection.isEncrypted(doc.pdfFile)
        if (lock.isFile) {
            val record = readLock(lock) ?: return false
            if (record.id != doc.id) return false
            val hash = runCatching { DigitalStorage.boundedHash(doc.pdfFile) }.getOrNull() ?: return false
            return record.pdfSha256 == hash && encrypted == true
        }
        // No record: only a genuinely plain PDF may leave; unknown shapes fail closed.
        return encrypted == false
    }

    /**
     * Whole-PDF export guard. A locked digital document may be shared as its verified encrypted
     * bytes (S2); a damaged, unknown-password or mid-transaction document may not be exported at
     * all, and no digital document is ever exported while a plaintext original still waits in the
     * private Vault purge area.
     */
    fun exportAllowed(context: Context, repo: ScanRepository, doc: ScanDocument): Boolean {
        if (doc.contentKind != ContentKind.DIGITAL) return true
        if (repo.vaultPendingPurgeExists(".digital-${doc.id}")) return false
        if (!shareAllowed(doc)) return false
        return when (state(context, repo, doc.id)) {
            PdfProtection.State.LOCKED, PdfProtection.State.NONE -> true
            else -> false
        }
    }

    // ------------------------------------------------------------------
    // Protect / unlock / change password
    // ------------------------------------------------------------------

    /**
     * Protects the canonical whole file (never a JPEG rebuild) with [password]. The original
     * bytes are replaced in place by an atomic rename; no plaintext copy survives in the
     * document folder, staging or the preview cache.
     */
    fun protect(context: Context, repo: ScanRepository, id: String, password: String): ScanDocument =
        synchronized(LOCK) {
            if (!writesEnabled(context, FLAG_PROTECT)) {
                throw IOException("Digital protection is not enabled")
            }
            require(PdfProtection.isEncodable(password)) { "Password must not be empty" }
            val dir = repo.resolveDocDir(id) ?: throw IOException("Digital document unavailable")
            val doc = DigitalStorage.verify(dir) ?: throw IOException("Digital document unavailable")
            when (state(context, repo, id)) {
                PdfProtection.State.NONE -> Unit
                PdfProtection.State.NEEDS_REPAIR -> throw IOException("Digital protection needs repair")
                PdfProtection.State.LOCKED -> throw IllegalStateException("Already protected; use Change password")
                else -> throw IOException("Digital document is not in a state ScanWhirl can protect")
            }
            val pdf = File(dir, DigitalStorage.PDF)
            val oldHash = DigitalStorage.boundedHash(pdf)
            val oldGeneration = doc.contentGeneration ?: throw IOException("Digital generation missing")
            val newGeneration = UUID.randomUUID().toString()
            val lockId = UUID.randomUUID().toString()
            val engine = engineFor(context)
            val work = OpStaging.create(context.filesDir)
            try {
                val before = engine.open(pdf)
                val fingerprint = try {
                    fingerprint(engine, before)
                } finally {
                    before.close()
                }
                val enc = File(work, "enc.pdf")
                PdfEncryptor.encrypt(pdf, enc, password)
                Durable.syncFile(enc)
                if (PdfProtection.isEncrypted(enc) != true) throw IOException("Protection could not be verified")
                val newHash = Sha256.of(enc)
                verifyParity(engine, enc, password, fingerprint, work)
                if (enc.length() !in 1..maxProtectedBytes()) {
                    throw IOException("This PDF is too large to protect safely on this phone")
                }
                OpFaults.at("digital_protect:staged")
                swapUnderRepositoryLock(repo, id, oldHash, oldGeneration, null) {
                    writePending(
                        context, Pending(
                            op = "protect", id = id, from = oldHash, fromGeneration = oldGeneration,
                            fromLock = "-", to = newHash, toGeneration = newGeneration, toLock = lockId
                        )
                    )
                    // Drop the cached proof of the old revision before its bytes change.
                    DigitalStorage.forget(dir)
                    // Lock first, then the destructive rename: a crash in between is the designed
                    // damaged state (record beside a plain PDF), never a plain PDF that looks unlocked.
                    Durable.atomicWriteText(lockFile(dir), encodeLock(LockRecord(id, newGeneration, newHash, lockId)))
                    Durable.syncDir(dir)
                    OpFaults.at("digital_protect:lock_written")
                    if (!enc.renameTo(pdf)) throw IOException("Could not protect this PDF")
                    Durable.syncDir(dir)
                    OpFaults.at("digital_protect:swapped")
                    OpFaults.at("digital_protect:before_manifest")
                    rewriteManifest(dir, newHash, newGeneration)
                    OpFaults.at("digital_protect:manifest")
                    pendingFile(context, id).delete()
                    Durable.syncDir(pendingDir(context))
                    dropPreviewCaches(context, id)
                    OpFaults.at("digital_protect:done")
                    DigitalStorage.verify(dir) ?: throw IOException("Protected document could not be verified")
                }
            } finally {
                OpStaging.release(work)
                engine.close()
            }
        }

    /**
     * A verified plaintext copy for the in-app PDF viewer / "unlocked copy" screen. The cache
     * file is named like the raster preview and is swept by the cold-start privacy sweep; the
     * grant's own staging copy is deleted before returning.
     */
    fun previewCopy(context: Context, repo: ScanRepository, id: String, password: String): File {
        val grant = checkPassword(context, repo, id, password)
        try {
            val outDir = File(context.cacheDir, "documents").apply { mkdirs() }
            val preview = File(outDir, "preview_$id.pdf")
            Durable.copyFile(grant.previewFile(), preview)
            return preview
        } finally {
            grant.close()
        }
    }

    /**
     * W7b-7: open a locked Vault entry through the protection flow. The canonical inside the
     * decrypted Vault session is still password-protected; this verifies its lock record and
     * returns a scoped plaintext viewer copy, deleted on failure. The Vault session copy is the
     * caller's to delete.
     */
    fun previewVaultCopy(context: Context, pdf: File, lock: File, password: String): File {
        if (!PdfProtection.isEncodable(password)) throw PdfProtection.WrongPassword("Empty password")
        // The decrypted preview belongs to exactly one Vault session and never to a provider tree.
        val session = com.scanwhirl.app.store.vault.VaultSession.sessionIdentity()
            ?: throw IOException("The Vault is locked")
        val record = readLock(lock) ?: throw IOException("The lock record is not readable")
        val hash = DigitalStorage.boundedHash(pdf)
        if (record.pdfSha256 != hash || PdfProtection.isEncrypted(pdf) != true) {
            throw IOException("The protected PDF does not match its lock record")
        }
        val engine = engineFor(context)
        try {
            val handle = try {
                engine.open(pdf, password)
            } catch (e: PdfEngineError.InvalidPassword) {
                throw PdfProtection.WrongPassword("Wrong password")
            }
            val outDir = File(context.cacheDir.canonicalFile, "vault_preview/$session").apply { mkdirs() }
            val out = File(outDir, "${record.id}.pdf")
            val tmp = File(outDir, "${record.id}.pdf.tmp")
            try {
                Durable.copyFile(handle.file, tmp)
                if (tmp.length() !in 1..DigitalStorage.MAX_PDF_BYTES) throw IOException("The preview is too large")
                // A relock or a different unlock while we were decrypting invalidates the copy.
                if (com.scanwhirl.app.store.vault.VaultSession.sessionIdentity() != session) {
                    throw IOException("The Vault session changed")
                }
                if (!tmp.renameTo(out)) throw IOException("Could not prepare the preview")
                return out
            } finally {
                tmp.delete()
                handle.close()
            }
        } finally {
            engine.close()
        }
    }

    /**
     * Proves [password] against the current encrypted revision and returns scoped decryption
     * material: a private, verified plaintext copy plus the revision identity it belongs to.
     * The caller must [Grant.close] it (or [unlock] consumes it). A wrong password throws
     * [PdfProtection.WrongPassword] and leaves no plaintext anywhere.
     */
    fun checkPassword(context: Context, repo: ScanRepository, id: String, password: String): Grant =
        synchronized(LOCK) {
            if (!writesEnabled(context, FLAG_PROTECT)) throw IOException("Digital protection is not enabled")
            if (!PdfProtection.isEncodable(password)) throw PdfProtection.WrongPassword("Empty password")
            val dir = repo.resolveDocDir(id) ?: throw IOException("Digital document unavailable")
            if (state(context, repo, id) != PdfProtection.State.LOCKED) {
                throw IOException("This PDF is not protected")
            }
            val lock = lockFile(dir)
            val record = readLock(lock) ?: throw IOException("The lock record is not readable")
            val pdf = File(dir, DigitalStorage.PDF)
            val hash = DigitalStorage.boundedHash(pdf)
            if (record.pdfSha256 != hash) throw IOException("The protected PDF changed")
            val engine = engineFor(context)
            val work = OpStaging.create(context.filesDir)
            var keep = false
            try {
                val handle = try {
                    engine.open(pdf, password)
                } catch (e: PdfEngineError.InvalidPassword) {
                    throw PdfProtection.WrongPassword("Wrong password")
                }
                val plain = File(work, "plain.pdf")
                val pageCount: Int
                val textDigest: String
                try {
                    val fp = fingerprint(engine, handle)
                    pageCount = handle.pageCount
                    textDigest = Sha256.of(fp.toByteArray(Charsets.UTF_8))
                    Durable.copyFile(handle.file, plain)
                } catch (e: PdfEngineError.InvalidPassword) {
                    throw PdfProtection.WrongPassword("Wrong password")
                } catch (e: PdfEngineError.UnsupportedFeature) {
                    throw IOException("This PDF's protection is not supported")
                } finally {
                    handle.close()
                }
                val plainHash = Sha256.of(plain)
                keep = true
                Grant(id, record.generation, record.pdfSha256, record.lockId, plain, pageCount, textDigest, plainHash)
            } finally {
                if (!keep) OpStaging.release(work)
                engine.close()
            }
        }

    /**
     * A verified decrypted revision. It owns exactly one private plaintext file, deleted on
     * [close]/[discard], after [unlock]/[changePassword], on failure and on session lock.
     */
    class Grant internal constructor(
        val docId: String,
        val generation: String,
        val pdfSha256: String,
        val lockId: String,
        internal val plain: File,
        val pageCount: Int,
        internal val textDigest: String,
        internal val plainSha256: String
    ) : Closeable {
        private var consumed = false

        /** The verified plaintext preview. It lives only as long as this grant. */
        fun previewFile(): File {
            check(!consumed) { "This password check is no longer valid" }
            return plain
        }

        /** Hands the plaintext to a consuming transaction; it must rename or delete it. */
        internal fun detach(): File {
            check(!consumed) { "This password check is no longer valid" }
            consumed = true
            return plain
        }

        fun discard() {
            if (consumed) return
            consumed = true
            plain.delete()
            plain.parentFile?.let { if (it.name.isNotEmpty() && it.list()?.isEmpty() == true) it.delete() }
        }

        override fun close() = discard()

        override fun toString(): String = "Grant(docId=$docId, generation=$generation)"
    }

    /**
     * Removes protection after a verified [grant]. The grant's revision must still be the
     * document's current revision (compare-and-swap on generation + canonical digest + lock
     * record), so an authorization can never outlive the bytes it described.
     */
    fun unlock(context: Context, repo: ScanRepository, grant: Grant): ScanDocument = synchronized(LOCK) {
        if (!writesEnabled(context, FLAG_PROTECT)) throw IOException("Digital protection is not enabled")
        val dir = repo.resolveDocDir(grant.docId) ?: throw IOException("Digital document unavailable")
        if (state(context, repo, grant.docId) != PdfProtection.State.LOCKED) {
            throw IOException("This PDF is not protected")
        }
        val record = readLock(lockFile(dir)) ?: throw IOException("The lock record is not readable")
        val pdf = File(dir, DigitalStorage.PDF)
        if (record.lockId != grant.lockId || record.generation != grant.generation ||
            record.pdfSha256 != grant.pdfSha256 || DigitalStorage.boundedHash(pdf) != grant.pdfSha256
        ) {
            throw PdfProtection.WrongPassword("The document changed after the password check")
        }
        val newGeneration = UUID.randomUUID().toString()
        val engine = engineFor(context)
        try {
            val handle = engine.open(grant.plain)
            val plainHash: String
            val pages: Int
            try {
                pages = handle.pageCount
                if (pages != grant.pageCount ||
                    Sha256.of(fingerprint(engine, handle).toByteArray(Charsets.UTF_8)) != grant.textDigest
                ) {
                    throw IOException("The decrypted copy does not match the protected PDF")
                }
                plainHash = DigitalStorage.boundedHash(grant.plain)
                if (plainHash != grant.plainSha256) throw IOException("The decrypted copy changed")
            } finally {
                handle.close()
            }
            swapUnderRepositoryLock(repo, grant.docId, grant.pdfSha256, grant.generation, grant.lockId) {
                writePending(
                    context, Pending(
                        op = "unlock", id = grant.docId, from = grant.pdfSha256,
                        fromGeneration = grant.generation, fromLock = grant.lockId,
                        to = plainHash, toGeneration = newGeneration,
                        toLock = UUID.randomUUID().toString()
                    )
                )
                DigitalStorage.forget(dir)
                val plain = grant.detach()
                try {
                    Durable.syncFile(plain)
                    OpFaults.at("digital_unlock:staged")
                    if (!plain.renameTo(pdf)) throw IOException("Could not unlock this PDF")
                } catch (e: Exception) {
                    // The grant material must never survive a failed unlock.
                    plain.delete()
                    throw e
                }
                Durable.syncDir(dir)
                OpFaults.at("digital_unlock:swapped")
                rewriteManifest(dir, plainHash, newGeneration)
                OpFaults.at("digital_unlock:manifest")
                // Only now may the lock label go: the plaintext canonical is durable and re-sealed.
                lockFile(dir).delete()
                Durable.syncDir(dir)
                pendingFile(context, grant.docId).delete()
                Durable.syncDir(pendingDir(context))
                dropPreviewCaches(context, grant.docId)
                OpFaults.at("digital_unlock:done")
                DigitalStorage.verify(dir) ?: throw IOException("Unlocked document could not be verified")
            }.also { dropEmptyStaging(grant) }
        } finally {
            grant.discard()
            engine.close()
        }
    }

    /**
     * Change password: verified decrypt, fresh encrypt, parity check, atomic swap and a new lock
     * record. The old password stops working only after the verified new bytes are durable.
     */
    fun changePassword(context: Context, repo: ScanRepository, grant: Grant, newPassword: String): ScanDocument =
        synchronized(LOCK) {
            if (!writesEnabled(context, FLAG_PROTECT)) throw IOException("Digital protection is not enabled")
            require(PdfProtection.isEncodable(newPassword)) { "Password must not be empty" }
            val dir = repo.resolveDocDir(grant.docId) ?: throw IOException("Digital document unavailable")
            if (state(context, repo, grant.docId) != PdfProtection.State.LOCKED) {
                throw IOException("This PDF is not protected")
            }
            val current = readLock(lockFile(dir)) ?: throw IOException("The lock record is not readable")
            val pdf = File(dir, DigitalStorage.PDF)
            if (current.lockId != grant.lockId || current.generation != grant.generation ||
                current.pdfSha256 != grant.pdfSha256 || DigitalStorage.boundedHash(pdf) != grant.pdfSha256
            ) {
                throw PdfProtection.WrongPassword("The document changed after the password check")
            }
            val newGeneration = UUID.randomUUID().toString()
            val newLockId = UUID.randomUUID().toString()
            val engine = engineFor(context)
            val work = OpStaging.create(context.filesDir)
            try {
                val handle = engine.open(grant.plain)
                val fingerprint = try {
                    val fp = fingerprint(engine, handle)
                    if (handle.pageCount != grant.pageCount ||
                        Sha256.of(fp.toByteArray(Charsets.UTF_8)) != grant.textDigest
                    ) {
                        throw IOException("The decrypted copy does not match the protected PDF")
                    }
                    fp
                } finally {
                    handle.close()
                }
                val enc = File(work, "enc.pdf")
                PdfEncryptor.encrypt(grant.plain, enc, newPassword)
                Durable.syncFile(enc)
                if (PdfProtection.isEncrypted(enc) != true) throw IOException("Protection could not be verified")
                val newHash = Sha256.of(enc)
                verifyParity(engine, enc, newPassword, fingerprint, work)
                if (enc.length() !in 1..maxProtectedBytes()) {
                    throw IOException("This PDF is too large to protect safely on this phone")
                }
                swapUnderRepositoryLock(repo, grant.docId, grant.pdfSha256, grant.generation, grant.lockId) {
                    writePending(
                        context, Pending(
                            op = "change", id = grant.docId, from = grant.pdfSha256,
                            fromGeneration = grant.generation, fromLock = grant.lockId,
                            to = newHash, toGeneration = newGeneration, toLock = newLockId
                        )
                    )
                    DigitalStorage.forget(dir)
                    Durable.atomicWriteText(
                        lockFile(dir), encodeLock(LockRecord(grant.docId, newGeneration, newHash, newLockId))
                    )
                    Durable.syncDir(dir)
                    OpFaults.at("digital_chpw:lock_written")
                    if (!enc.renameTo(pdf)) throw IOException("Could not change the PDF password")
                    Durable.syncDir(dir)
                    OpFaults.at("digital_chpw:swapped")
                    rewriteManifest(dir, newHash, newGeneration)
                    OpFaults.at("digital_chpw:manifest")
                    pendingFile(context, grant.docId).delete()
                    Durable.syncDir(pendingDir(context))
                    dropPreviewCaches(context, grant.docId)
                    OpFaults.at("digital_chpw:done")
                    DigitalStorage.verify(dir) ?: throw IOException("Protected document could not be verified")
                }
            } finally {
                grant.discard()
                OpStaging.release(work)
                engine.close()
            }
        }

    // ------------------------------------------------------------------
    // Recovery
    // ------------------------------------------------------------------

    internal data class Pending(
        val op: String,
        val id: String,
        val from: String,
        val fromGeneration: String,
        val fromLock: String,
        val to: String,
        val toGeneration: String,
        val toLock: String
    )

    private fun encodePending(p: Pending): String = buildString {
        append(PENDING_HEADER).append('\n')
        append("op=").append(p.op).append('\n')
        append("id=").append(p.id).append('\n')
        append("from=").append(p.from).append('\n')
        append("fromGeneration=").append(p.fromGeneration).append('\n')
        append("fromLock=").append(p.fromLock).append('\n')
        append("to=").append(p.to).append('\n')
        append("toGeneration=").append(p.toGeneration).append('\n')
        append("toLock=").append(p.toLock).append('\n')
    }

    private fun readPending(file: File): Pending? {
        if (!DigitalStorage.owned(file) || !file.isFile || file.length() !in 1..PENDING_MAX_BYTES) return null
        val lines = runCatching { file.readLines() }.getOrNull() ?: return null
        if (lines.size != 9 || lines[0] != PENDING_HEADER) return null
        val values = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val eq = line.indexOf('=')
            if (eq <= 0 || values.put(line.substring(0, eq), line.substring(eq + 1)) != null) return null
        }
        val op = values["op"]?.takeIf { it in setOf("protect", "unlock", "change") } ?: return null
        val id = values["id"]?.takeIf { ID.matches(it) } ?: return null
        val from = values["from"]?.takeIf { SHA.matches(it) } ?: return null
        val fromGeneration = values["fromGeneration"]?.takeIf { UUID_RE.matches(it) } ?: return null
        val fromLock = values["fromLock"]?.takeIf { it == "-" || UUID_RE.matches(it) } ?: return null
        val to = values["to"]?.takeIf { SHA.matches(it) } ?: return null
        val toGeneration = values["toGeneration"]?.takeIf { UUID_RE.matches(it) } ?: return null
        val toLock = values["toLock"]?.takeIf { UUID_RE.matches(it) } ?: return null
        return Pending(op, id, from, fromGeneration, fromLock, to, toGeneration, toLock)
    }

    private fun writePending(context: Context, pending: Pending) {
        val dir = pendingDir(context)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Could not prepare digital protection")
        Durable.atomicWriteText(File(dir, pending.id), encodePending(pending))
        Durable.syncDir(dir)
    }

    /**
     * Startup recovery for every protection transaction. Returns how many were resolved.
     * A record whose canonical matches neither side is retained (unknown is never "done").
     */
    fun recover(context: Context, repo: ScanRepository): Int {
        synchronized(LOCK) {
            val dir = pendingDir(context)
            if (!dir.isDirectory) return 0
            var done = 0
            dir.listFiles().orEmpty().filter { it.isFile }.forEach { file ->
                if (runCatching { recoverPending(context, repo, file) }.getOrDefault(false)) done++
            }
            return done
        }
    }

    private fun recoverPending(context: Context, repo: ScanRepository, file: File): Boolean {
        val pending = readPending(file) ?: return false
        val dir = repo.resolveDocDir(pending.id)
        if (dir == null) {
            // The document left the live library (Vault, Trash or deletion). The transaction's
            // bytes are no longer authoritative here, so the record owns nothing and is dropped;
            // a restored copy carries its own verified lock record.
            file.delete()
            file.parentFile?.let { Durable.syncDir(it) }
            return true
        }
        val pdf = File(dir, DigitalStorage.PDF)
        if (!pdf.isFile) return false
        val hash = runCatching { DigitalStorage.boundedHash(pdf) }.getOrNull() ?: return false
        return when (hash) {
            pending.to -> {
                rewriteManifest(dir, pending.to, pending.toGeneration)
                if (pending.op == "unlock") {
                    lockFile(dir).delete()
                    Durable.syncDir(dir)
                } else {
                    Durable.atomicWriteText(
                        lockFile(dir),
                        encodeLock(LockRecord(pending.id, pending.toGeneration, pending.to, pending.toLock))
                    )
                    Durable.syncDir(dir)
                }
                DigitalStorage.forget(dir)
                dropPreviewCaches(context, pending.id)
                DigitalStorage.verify(dir) ?: return false
                file.delete()
                file.parentFile?.let { Durable.syncDir(it) }
                true
            }
            pending.from -> {
                // The destructive step never happened. Restore the pre-transaction label.
                when (pending.op) {
                    "protect" -> lockFile(dir).delete()
                    "change" -> if (pending.fromLock != "-") {
                        Durable.atomicWriteText(
                            lockFile(dir),
                            encodeLock(LockRecord(pending.id, pending.fromGeneration, pending.from, pending.fromLock))
                        )
                    }
                    // unlock: the old lock record is untouched and still describes these bytes.
                    else -> Unit
                }
                Durable.syncDir(dir)
                DigitalStorage.forget(dir)
                DigitalStorage.verify(dir) ?: return false
                file.delete()
                file.parentFile?.let { Durable.syncDir(it) }
                true
            }
            else -> false
        }
    }

    // ------------------------------------------------------------------
    // Manifest and cache helpers
    // ------------------------------------------------------------------

    /**
     * Re-seals `pages.v1` and `meta.txt` for the canonical bytes that are already in place.
     * Only the digest, length and generation change; the verified page list and every
     * user-visible metadata line are carried over unchanged.
     */
    private fun rewriteManifest(dir: File, newHash: String, newGeneration: String) {
        val pdf = File(dir, DigitalStorage.PDF)
        val bytes = pdf.length()
        if (bytes !in 1..DigitalStorage.MAX_PDF_BYTES) throw IOException("Digital PDF too large")
        val manifest = File(dir, DigitalStorage.PAGES)
        val lines = DigitalStorage.boundedLines(manifest, DigitalStorage.MAX_MANIFEST_BYTES)
        if (lines.size < 3 || lines[0] != "scanwhirl-pages-v1") throw IOException("Digital manifest unreadable")
        val pages = lines.size - 2
        if (pages !in 1..DigitalStorage.MAX_PAGES) throw IOException("Digital page count invalid")
        Durable.atomicWrite(
            manifest,
            (listOf(lines[0], newHash) + lines.drop(2)).joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
        )
        val manifestHash = Sha256.of(manifest)
        val meta = File(dir, DigitalStorage.META)
        val metaLines = DigitalStorage.boundedLines(meta, DigitalStorage.MAX_META_BYTES)
        if (metaLines.size < 10) throw IOException("Digital metadata unreadable")
        val rewritten = metaLines.take(3) + metaLines.drop(3).map { line ->
            when (line.substringBefore('=')) {
                "pdf_sha256" -> "pdf_sha256=$newHash"
                "pdf_bytes" -> "pdf_bytes=$bytes"
                "pdf_pages" -> "pdf_pages=$pages"
                "pdf_generation" -> "pdf_generation=$newGeneration"
                "page_manifest_sha256" -> "page_manifest_sha256=$manifestHash"
                else -> line
            }
        }
        Durable.atomicWrite(meta, rewritten.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8))
        Durable.syncDir(dir)
    }

    /** One string that proves the page graph and the selectable text survived the rewrite. */
    private fun fingerprint(engine: DigitalPdfEngine, handle: DigitalPdfHandle): String {
        val geometry = engine.inspectPages(handle)
        val text = engine.extractText(handle)
        return buildString {
            append("pages=").append(handle.pageCount).append('\n')
            geometry.forEach { page ->
                append(page.index).append(':').append(page.mediaBox).append('|')
                append(page.cropBox).append('|').append(page.rotation).append('\n')
            }
            text.forEach { page ->
                append("t").append(page.index).append(':')
                append(Sha256.of(page.text.toByteArray(Charsets.UTF_8))).append('\n')
            }
        }
    }

    /** Re-opens a freshly written protected canonical and proves the same pages and text. */
    private fun verifyParity(
        engine: DigitalPdfEngine,
        encrypted: File,
        password: String,
        expected: String,
        work: File
    ) {
        val plainBytes = try {
            if (encrypted.length() > PdfDecryptor.maxInMemoryBytes()) {
                throw IOException("This PDF is too large to protect safely on this phone")
            }
            PdfDecryptor.decrypt(encrypted.readBytes(), password)
        } catch (e: PdfDecryptor.WrongPassword) {
            throw IOException("Protection could not be verified")
        } catch (e: PdfDecryptor.Unsupported) {
            throw IOException("This PDF's protection is not supported")
        }
        val plain = File(work, "verify.pdf")
        try {
            Durable.writeFile(plain, plainBytes)
            val handle = engine.open(plain)
            try {
                if (fingerprint(engine, handle) != expected) {
                    throw IOException("Protection changed the PDF's pages or text")
                }
            } finally {
                handle.close()
            }
        } finally {
            plain.delete()
        }
    }

    /** No digital preview, viewer copy or search index may outlive a protection change. */
    private fun dropPreviewCaches(context: Context, id: String) {
        DigitalStorage.deleteOwnedTree(File(context.cacheDir.canonicalFile, "digital_previews/$id"))
        File(context.cacheDir, "documents").let { File(it, "preview_$id.pdf").delete() }
        File(context.cacheDir, "preview_$id.pdf").delete()
        File(context.cacheDir, "vault_open").let { File(it, id).deleteRecursively() }
        DigitalStorage.deleteOwnedTree(File(context.filesDir.canonicalFile, "digital_index_v1/$id"))
    }

    /** After a successful unlock the grant's private working folder is empty and is ours. */
    private fun dropEmptyStaging(grant: Grant) {
        val work = grant.plain.parentFile ?: return
        if (work.list()?.isEmpty() == true) work.delete()
    }
}
