package com.scanwhirl.app.store.vault

import android.content.Context
import android.util.Base64
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DigitalStorage
import com.scanwhirl.app.store.OpFaults
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.util.DigitalProtection
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PageOrder
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.Sha256
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The v2 Vault (design §4.1): private files encrypted on this phone.
 *
 * Layout under `filesDir/vault2/`:
 *   - `recovery.bin`: the vault key wrapped by the recovery code (PBKDF2). Its presence is
 *     "the Vault is set up"; it is portable, so a `.swvault` backup restores from the code alone.
 *   - `passcode.bin`: the same key wrapped by the 6+ digit passcode.
 *   - `keystore.bin`: the same key wrapped by the auth-bound Android Keystore key; unwrapping it
 *     needs a `BiometricPrompt` CryptoObject (fingerprint/face), see [VaultKeys].
 *   - `<documentId>/`: `manifest.enc` plus one `fNNNN.enc` per source file. Manifests and
 *     every file are AES-256-GCM; nothing under this directory is readable plaintext.
 *   - `passwords.bin`: PDF passwords remembered for documents ([VaultPasswords]), the same
 *     AES-256-GCM container under the vault key.
 *
 * The unlocked key lives in [VaultSession], not in this object, so every screen (the Vault
 * screen, a PDF viewer, [VaultPasswords] for lane L3) sees one lock state and the 2-minute
 * background grace expires the key once for all of them.
 *
 * [addDocument] encrypts every file of a library document into a hidden staging folder,
 * decrypts it again to verify every SHA-256, publishes the entry atomically, then moves the
 * original to Trash and purges it. A fault before the publish leaves the original untouched;
 * a fault after it is finished by [recover] on the next start.
 *
 * Real-device Keystore behaviour is DEVICE-UNPROVEN (Robolectric has no hardware Keystore;
 * tests use the [VaultKeys] seam).
 */
/** A2: a raster move-back would strip an independent PDF password; the entry is kept. */
class VaultPdfPasswordException : IOException("This PDF has its own password")

class VaultStore(
    private val context: Context,
    private val repo: ScanRepository,
    private val keys: VaultKeys = AndroidVaultKeys(),
    private val gate: VaultPasscodeGate = VaultPasscodeGate.shared(context),
    private val iterations: Int = VaultCrypto.PBKDF2_ITERATIONS
) {

    companion object {
        const val MIN_PASSCODE_LENGTH = 6

        private val LOCK = Any()
        private const val VAULT_DIR = "vault2"
        private const val OPEN_DIR = "vault_open"
        private const val PASSCODE_FILE = "passcode.bin"
        private const val RECOVERY_FILE = "recovery.bin"
        private const val KEYSTORE_FILE = "keystore.bin"
        private const val MANIFEST_FILE = "manifest.enc"
        private const val STAGING_PREFIX = ".incoming-"
        private const val RESTORE_PREFIX = ".restore-"
        private const val ADDING_PREFIX = ".adding-"
        private const val MOVING_PREFIX = ".moving-"
        private const val MOVING_RASTER_PREFIX = ".moving-raster-"
        private const val RESTORING_FILE = ".restoring"
        private const val ADOPTING_ONE_PREFIX = ".adopting-"
        private const val MANIFEST_VERSION = "v1"
        /** Digital entries carry page/canonical identity; older readers reject this version. */
        private const val MANIFEST_VERSION_DIGITAL = "v2"
        private const val KIND_RASTER = "raster-v1"
        private const val KIND_DIGITAL = "digital-v1"
        // VaultBackup allows 10,000 files per entry, one of which is the manifest.
        internal const val MAX_ENTRY_RECORDS = 9_999
        internal const val MAX_MANIFEST_BYTES = 8L * 1024 * 1024
        internal const val MAX_RECORD_BYTES = 1024L * 1024 * 1024
        private val STORED_NAME = Regex("[A-Za-z0-9._-]{1,255}")
        private val SHA256 = Regex("[a-f0-9]{64}")

        /** SEC1 1.3.0: test seam for caller-owned key wipes; null in production. */
        @androidx.annotation.VisibleForTesting
        internal var keyWipeProbe: ((String) -> Unit)? = null

        /** SEC2 LOW: test seam for the Vault-backup import key wipe. */
        @androidx.annotation.VisibleForTesting
        internal var importKeyWipeProbe: (() -> Unit)? = null

        /** Test seam: runs immediately before the Vault source revision compare-and-swap. */
        @Volatile
        internal var beforePurgeForTests: ((String) -> Unit)? = null

        private fun wipeKey(key: ByteArray, where: String) {
            key.fill(0)
            keyWipeProbe?.invoke(where)
        }

        internal fun isSafeEntryId(id: String): Boolean =
            id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

        internal fun isSafeStoredName(name: String): Boolean =
            STORED_NAME.matches(name) && !name.startsWith('.') &&
                !name.endsWith('.') && !name.endsWith(".part", ignoreCase = true) &&
                !name.equals(MANIFEST_FILE, ignoreCase = true) &&
                !name.equals("$MANIFEST_FILE.tmp", ignoreCase = true)

        /** Reject aliases as well as escapes; record names must identify distinct actual files. */
        internal fun containedFile(root: File, relative: String): File {
            val base = root.canonicalFile
            val child = File(base, relative).absoluteFile
            if (!child.path.startsWith(base.path + File.separator) || child.canonicalFile != child) {
                throw VaultAuthException("Damaged Vault entry")
            }
            return child
        }
    }

    data class Setup(val recoveryCode: String) {
        // LOW (T18 review): a data class toString prints every field. The one-time code must
        // never appear in a log, a crash report or a debugging screenshot.
        override fun toString(): String = "Setup(recoveryCode=<redacted>)"
    }

    /**
     * A new recovery code that is sealed but NOT written yet (review H2). The old wrap stays
     * active until [commitRecoveryCode] runs after the four-character check, so abandoning the
     * flow (or losing this object with the process) can never lock the user out.
     *
     * [preparedFor] is the non-secret identity of the Vault that sealed it (review MUST-FIX 1):
     * a candidate can only ever be written into that same Vault, never into one restored later.
     */
    class RecoveryReplacement internal constructor(
        /** Grouped for display ("ABCD EFGH ..."). Shown once, never stored. */
        val code: String,
        internal val blob: ByteArray,
        internal val preparedFor: String?
    ) {
        override fun toString(): String = "RecoveryReplacement(code=<redacted>)"
    }

    data class Entry(
        val id: String,
        val name: String,
        val createdAt: Long,
        val addedAt: Long,
        val pageCount: Int,
        val fileCount: Int,
        val sizeBytes: Long,
        /** W7b-7: a digital authority, read-only in the Vault. */
        val digital: Boolean = false,
        /** The canonical PDF still carries its own password. */
        val locked: Boolean = false
    )

    /** A decrypted document in `cacheDir/vault_open/<id>`, deleted by [lock]. */
    data class Opened(
        val id: String,
        val name: String,
        val dir: File,
        val pageFiles: List<File>,
        val pdfFile: File,
        val digital: Boolean = false,
        val locked: Boolean = false
    )

    data class UnlockResult(val ok: Boolean, val pauseMillis: Long = 0, val triesLeft: Int = 0)

    private data class FileRecord(val rel: String, val stored: String, val size: Long, val sha: String)

    private data class Manifest(
        val id: String,
        val name: String,
        val createdAt: Long,
        val addedAt: Long,
        val pageCount: Int,
        /** Declared PDF member; legacy page-only documents have no PDF. */
        val pdf: String?,
        val files: List<FileRecord>,
        val kind: String = KIND_RASTER,
        val locked: Boolean = false,
        /** W7b-7 digital identity: canonical bytes and the verified page manifest. */
        val pdfSha256: String? = null,
        val pageManifestSha256: String? = null
    ) {
        val digital: Boolean get() = kind == KIND_DIGITAL

        fun toEntry() = Entry(
            id = id,
            name = name,
            createdAt = createdAt,
            addedAt = addedAt,
            pageCount = pageCount,
            fileCount = files.size,
            sizeBytes = files.sumOf { it.size },
            digital = digital,
            locked = locked
        )
    }

    private val vaultDir: File
        get() = File(context.filesDir, VAULT_DIR)

    private val openDir: File
        get() = File(context.cacheDir, OPEN_DIR)

    init {
        // V2: one process-wide session, so it owns the lifetime of every decrypted copy.
        // The callback only touches this app's vault_open directory, never a library file.
        VaultSession.registerOpenCopyWipe {
            val cache = context.applicationContext.cacheDir
            File(cache, OPEN_DIR).deleteRecursively()
            // W7b-7: a decrypted Vault preview belongs to the session too.
            File(cache, "vault_preview").deleteRecursively()
        }
    }

    // ------------------------------------------------------------------
    // Setup and unlock
    // ------------------------------------------------------------------

    fun isSetUp(): Boolean = File(vaultDir, RECOVERY_FILE).let { it.isFile && it.length() > 0 }

    /**
     * The non-secret pending-completion marker (review H1): a Vault exists whose one-time
     * recovery code has not passed its four-character check yet. Authentication and
     * recovery-code (re)enrollment stay available; normal use and every migration wait.
     */
    fun isConfirmationPending(): Boolean = isSetUp() && Prefs.vaultSetupConfirmPending(context)

    /** The four-character check passed for the code that is active now. */
    fun markConfirmationPassed() {
        if (!isConfirmationPending()) return
        // Fail closed (review MUST-FIX 2): a marker that cannot be cleared must never be
        // reported as a finished setup.
        if (!Prefs.setVaultSetupConfirmPending(context, false)) {
            throw IOException("Could not save the Vault setup state")
        }
    }

    /**
     * Non-secret identity of the active recovery wrap (SHA-256 of `recovery.bin`), or null when
     * this phone has no Vault. It changes when the Vault is re-created or restored, so a code
     * sealed for one Vault can never be written into another (review MUST-FIX 1).
     */
    fun vaultIdentity(): String? = synchronized(LOCK) {
        val file = File(vaultDir, RECOVERY_FILE)
        if (!file.isFile || file.length() == 0L) null else Sha256.of(file)
    }

    fun isUnlocked(): Boolean = VaultSession.isUnlocked()

    /**
     * True when the fingerprint path can be attempted: a Keystore wrap exists on this phone,
     * the Keystore opens, and its auth-bound key has not been invalidated. The screen still
     * asks `BiometricManager.canAuthenticate(BIOMETRIC_STRONG)` before offering it.
     */
    fun canUseBiometric(): Boolean =
        File(vaultDir, KEYSTORE_FILE).isFile && keys.isAvailable() && keys.hasKey()

    fun hasLegacyPin(): Boolean = Prefs.hasVaultPin(context)

    fun verifyLegacyPin(pin: String): Boolean = Prefs.verifyVaultPin(context, pin)

    /**
     * First-run setup: one random vault key, wrapped by the passcode and by a new recovery
     * code. The code is returned once (formatted in groups of four); it is never stored.
     */
    fun setup(passcode: String): Setup = synchronized(LOCK) {
        if (isSetUp()) throw IllegalStateException("The Vault is already set up")
        requireValidPasscode(passcode)
        if (!vaultDir.mkdirs() && !vaultDir.isDirectory) throw IOException("Could not open the Vault folder")
        // A setup that died before its "set up" blob belongs to no Vault: its leftovers must
        // never be published as, or shadow, a passcode wrap (review MUST-FIX 2).
        clearIncompleteProvisioning()

        val key = VaultCrypto.newKey()
        try {
            val recoveryCode = VaultCrypto.generateRecoveryCode()
            val passBlob = VaultKeyWrap.seal(key, passcode, VaultCrypto.newSalt(), iterations)
            val recoveryBlob = VaultKeyWrap.seal(key, recoveryCode, VaultCrypto.newSalt(), iterations)

            Durable.atomicWrite(File(vaultDir, PASSCODE_FILE), passBlob)
            // Non-secret pending marker BEFORE the "set up" blob: a Vault can never exist with an
            // unconfirmed recovery code and no marker, even if the process dies right here. It is
            // cleared only by markConfirmationPassed() after the four-character check.
            if (!Prefs.setVaultSetupConfirmPending(context, true)) {
                // Fail closed: without the marker the check could be skipped, so nothing is published.
                File(vaultDir, PASSCODE_FILE).delete()
                throw IOException("Could not start the Vault setup")
            }
            try {
                // Written last: its presence is the "set up" marker.
                Durable.atomicWrite(File(vaultDir, RECOVERY_FILE), recoveryBlob)
                Durable.syncDir(vaultDir)
            } catch (e: Exception) {
                // The transaction did not complete (a write failed): leave nothing that looks
                // provisioned. A real process kill cannot run this, so recover() and the backup
                // restore also clear such leftovers (review MUST-FIX 2).
                File(vaultDir, PASSCODE_FILE).delete()
                throw e
            }
            VaultSession.open(key)
            return@synchronized Setup(VaultCrypto.formatRecoveryCode(recoveryCode))
        } finally {
            wipeKey(key, "setup")
        }
    }

    fun unlockWithPasscode(passcode: String): UnlockResult = synchronized(LOCK) {
        val paused = gate.pauseMillis()
        if (paused > 0) return UnlockResult(false, paused, gate.triesLeft())
        if (!isSetUp()) return UnlockResult(false)

        val key = try {
            VaultKeyWrap.open(VaultControlBlobs.read(File(vaultDir, PASSCODE_FILE), VaultControlBlobs.MAX_WRAP_BYTES), passcode)
        } catch (e: Exception) {
            null
        }
        if (key == null) {
            return UnlockResult(false, gate.onWrong(), gate.triesLeft())
        }
        try {
            gate.onSuccess()
            VaultSession.open(key)
            // A digital purge or move-out that could not authenticate while locked is retried now.
            runCatching { recover() }
            migrateRestoredLegacy()
            return@synchronized UnlockResult(true, triesLeft = gate.triesLeft())
        } finally {
            wipeKey(key, "passcode")
        }
    }

    /** Recovery-code unlock (also after restoring a backup on a new phone). */
    fun unlockWithRecovery(code: String): Boolean = synchronized(LOCK) {
        if (!isSetUp() || !VaultCrypto.isRecoveryCode(code)) return false
        val key = try {
            VaultKeyWrap.open(
                VaultControlBlobs.read(File(vaultDir, RECOVERY_FILE), VaultControlBlobs.MAX_WRAP_BYTES),
                VaultCrypto.normalizeRecoveryCode(code)
            )
        } catch (e: Exception) {
            null
        } ?: return false
        try {
            return@synchronized finishRecoveryUnlock(key)
        } finally {
            wipeKey(key, "recovery")
        }
    }

    /**
     * The backup code sheet checks a snapshot off-main, before it accepts any unlock effects.
     * [accept] runs after derivation and can refuse a dismissed sheet. Neither the session nor
     * the attempt gate is touched by a wrong code, a cancelled check, or a replaced recovery wrap.
     */
    internal suspend fun unlockWithRecoveryForBackup(code: String, accept: suspend () -> Boolean): Boolean {
        if (!VaultCrypto.isRecoveryCode(code)) return false
        val file = File(vaultDir, RECOVERY_FILE)
        val blob = synchronized(LOCK) {
            runCatching { VaultControlBlobs.read(file, VaultControlBlobs.MAX_WRAP_BYTES) }.getOrNull()
        } ?: return false
        val key = try {
            VaultKeyWrap.open(blob, VaultCrypto.normalizeRecoveryCode(code))
        } catch (_: VaultAuthException) {
            return false
        }
        try {
            if (!accept()) return false
            val jobContext = currentCoroutineContext()
            return synchronized(LOCK) {
                val current = runCatching { VaultControlBlobs.read(file, VaultControlBlobs.MAX_WRAP_BYTES) }.getOrNull()
                if (current == null || !current.contentEquals(blob)) return@synchronized false
                // Commit point. The following existing unlock transaction must not be interrupted.
                jobContext.ensureActive()
                finishRecoveryUnlock(key)
            }
        } finally {
            key.fill(0)
        }
    }

    private fun finishRecoveryUnlock(key: ByteArray): Boolean {
        gate.onSuccess()
        VaultSession.open(key)
        runCatching { recover() }
        migrateRestoredLegacy()
        return true
    }

    /**
     * Prepares the fingerprint unlock: the Keystore decrypt that `BiometricPrompt` must
     * authorize. The wrap file is dropped when the key was invalidated, so the screen falls
     * back to the passcode and the next passcode unlock re-wraps with a fresh key.
     */
    fun beginBiometricUnlock(): VaultKeyChallenge = synchronized(LOCK) {
        val blob = File(vaultDir, KEYSTORE_FILE)
        if (!blob.isFile) throw VaultAuthException("No fingerprint key on this phone")
        try {
            keys.challenge(VaultControlBlobs.read(blob, VaultControlBlobs.MAX_WRAP_BYTES))
        } catch (e: VaultKeyInvalidatedException) {
            blob.delete()
            throw e
        }
    }

    /** Completes the fingerprint unlock after the prompt authorized the challenge's cipher. */
    fun completeBiometricUnlock(challenge: VaultKeyChallenge): Boolean = synchronized(LOCK) {
        val key = try {
            challenge.complete()
        } catch (e: VaultAuthException) {
            // The wrap belongs to another key (old alias, reinstall): rebuild it next unlock.
            File(vaultDir, KEYSTORE_FILE).delete()
            return false
        }
        try {
            if (key.size != VaultCrypto.KEY_BYTES) return@synchronized false
            gate.onSuccess()
            VaultSession.open(key)
            migrateRestoredLegacy()
            return@synchronized true
        } finally {
            wipeKey(key, "biometric")
        }
    }

    /** Drops the key and every decrypted copy. */
    fun lock() = synchronized(LOCK) {
        VaultSession.close()
        openDir.deleteRecursively()
    }

    fun changePasscode(passcode: String) = synchronized(LOCK) {
        val key = requireKey()
        requireCompleted()
        requireValidPasscode(passcode)
        Durable.atomicWrite(
            File(vaultDir, PASSCODE_FILE),
            VaultKeyWrap.seal(key, passcode, VaultCrypto.newSalt(), iterations)
        )
    }

    /**
     * Seals a new recovery code without writing it (review H2). The old wrap stays active until
     * [commitRecoveryCode] runs after the four-character check, so an abandoned flow leaves the
     * old code working. Allowed while the setup check is pending: this is the (re)enrollment.
     */
    fun prepareRecoveryCode(): RecoveryReplacement = synchronized(LOCK) {
        val key = requireKey()
        val code = VaultCrypto.generateRecoveryCode()
        RecoveryReplacement(
            VaultCrypto.formatRecoveryCode(code),
            VaultKeyWrap.seal(key, code, VaultCrypto.newSalt(), iterations),
            vaultIdentity()
        )
    }

    /**
     * Atomically replaces the recovery wrap with [replacement] (same format, no migration).
     * The candidate must have been sealed by THIS Vault: a code prepared before a re-create or
     * a restore is rejected under the lock instead of overwriting the new Vault's wrap.
     */
    fun commitRecoveryCode(replacement: RecoveryReplacement) = synchronized(LOCK) {
        requireKey()
        if (vaultIdentity() != replacement.preparedFor) throw VaultStaleReplacementException()
        Durable.atomicWrite(File(vaultDir, RECOVERY_FILE), replacement.blob)
    }

    // ------------------------------------------------------------------
    // Entries
    // ------------------------------------------------------------------

    fun listEntries(): List<Entry> = synchronized(LOCK) {
        val key = requireKey()
        entryDirs().mapNotNull { dir ->
            try {
                readManifest(dir, key).toEntry()
            } catch (e: Exception) {
                null
            }
        }.sortedByDescending { it.addedAt }
    }

    fun count(): Int = synchronized(LOCK) { entryDirs().size }

    fun totalFiles(): Int = synchronized(LOCK) { listEntries().sumOf { it.fileCount } }

    fun totalBytes(): Long = synchronized(LOCK) { listEntries().sumOf { it.sizeBytes } }

    fun hasEntry(id: String): Boolean = File(vaultDir, id).let { it.isDirectory && File(it, MANIFEST_FILE).isFile }

    /**
     * SECURITY_JUDGE 1.3.0 finding 2: the encrypted entry is published, but the
     * plaintext original may still be waiting in the private purge area.
     * [purgeComplete] is false in that case; the durable marker is kept so the
     * next Vault open retries. The UI must report this honestly.
     */
    data class AddResult(val entry: Entry, val purgeComplete: Boolean)

    /** Entry-only convenience for callers that do not show an outcome message. */
    fun addDocument(docId: String): Entry = addDocumentWithResult(docId).entry

    /**
     * Encrypts every file of the library document [docId], verifies the encrypted copy,
     * publishes it, then moves the plain original to a PRIVATE purge area (never the
     * ordinary Trash) and purges it with a checked result.
     *
     * W7b-7: the document may be a digital authority. Every authoritative member
     * (`scan.pdf`, `meta.txt`, `pages.v1` and an optional lock record) is encrypted under
     * the Vault key; the plaintext digital folder moves to the same private purge area and
     * is never put in a listable Trash. A protected canonical keeps its password.
     */
    fun addDocumentWithResult(docId: String): AddResult = synchronized(LOCK) {
        val key = requireKey()
        requireCompleted()
        val doc = repo.getDocument(docId) ?: throw IOException("This document no longer exists")
        val src = repo.resolveDocDir(docId) ?: throw IOException("This document no longer exists")
        if (!src.isDirectory) throw IOException("This document no longer exists")
        val digital = doc.contentKind == ContentKind.DIGITAL
        if (digital && !DigitalProtection.writesEnabled(context, DigitalProtection.FLAG_VAULT)) {
            throw IOException("The digital Vault is not enabled")
        }
        if (digital) {
            // A damaged or unknown-password digital authority is never adopted.
            when (DigitalProtection.state(context, repo, docId)) {
                PdfProtection.State.NONE, PdfProtection.State.LOCKED -> Unit
                else -> throw IOException("This PDF's protection cannot be verified")
            }
        }
        val target = File(vaultDir, docId)
        if (target.exists()) throw IllegalStateException("This document is already in the Vault")
        if (!vaultDir.mkdirs() && !vaultDir.isDirectory) throw IOException("Could not open the Vault folder")

        val staging = File(vaultDir, "$STAGING_PREFIX$docId-${UUID.randomUUID().toString().take(8)}")
        if (!staging.mkdirs()) throw IOException("Could not open the Vault folder")
        var published = false

        try {
            OpFaults.at("vault:add:start")
            val files = src.walkTopDown()
                .filter { it.isFile }
                .sortedBy { it.relativeTo(src).invariantSeparatorsPath }
                .mapIndexed { index, file ->
                    if (digital && file.name !in DigitalStorage.members + DigitalStorage.optionalMembers) {
                        throw IOException("Unexpected digital member in the Vault source")
                    }
                    val stored = "f%04d.enc".format(index)
                    val digest = Sha256.of(file)
                    VaultCrypto.encryptFile(file, File(staging, stored), key)
                    OpFaults.at("vault:file")
                    FileRecord(
                        rel = file.relativeTo(src).invariantSeparatorsPath,
                        stored = stored,
                        size = file.length(),
                        sha = digest
                    )
                }
                .toList()
            if (files.isEmpty()) throw IOException("This document has no files")
            val pdfRelative = doc.pdfFile.takeIf { it.isFile }?.relativeTo(src)?.invariantSeparatorsPath
            val manifest = Manifest(
                id = docId,
                name = doc.name,
                createdAt = doc.createdAt,
                addedAt = System.currentTimeMillis(),
                pageCount = doc.pageCount,
                pdf = pdfRelative,
                files = files,
                kind = if (digital) KIND_DIGITAL else KIND_RASTER,
                locked = digital && doc.isLocked,
                pdfSha256 = if (digital) files.firstOrNull { it.rel == DigitalStorage.PDF }?.sha else null,
                pageManifestSha256 = if (digital) files.firstOrNull { it.rel == DigitalStorage.PAGES }?.sha else null
            )
            validateManifest(manifest)
            writeManifest(staging, manifest, key)
            OpFaults.at("vault:encrypted")

            verifyEntry(staging, manifest, key)
            OpFaults.at("vault:verified")

            // S6A: local provenance, fsynced BEFORE publication. Backup restore never creates
            // this marker; a matching entry id alone is not authority to delete an original.
            // W7b-7: a digital marker binds the exact source revision and encryption kind.
            val pending = buildString {
                if (digital) {
                    appendLine("v2")
                    appendLine(docId)
                    appendLine("source-kind=digital")
                    appendLine("source-generation=${doc.contentGeneration}")
                    appendLine("source-hash=${doc.contentSha256}")
                } else {
                    appendLine("v1")
                    appendLine(docId)
                }
                staging.listFiles()!!.sortedBy { it.name }.forEach { file ->
                    appendLine("${file.name}\t${file.length()}")
                }
            }
            Durable.atomicWriteText(File(vaultDir, "$ADDING_PREFIX$docId"), pending)
            Durable.syncDir(vaultDir)
            if (!staging.renameTo(target)) throw IOException("Could not add this document to the Vault")
            published = true
            Durable.syncDir(vaultDir)
            OpFaults.at("vault:published")

            // SEC1 1.3.0: the plaintext original goes straight to a private area,
            // never into the ordinary (listable, restorable) Trash. If the move
            // fails the original stays in the Library, the durable marker is kept
            // for recover(), and the honest result says cleanup is not finished.
            val moved = if (digital) {
                moveDigitalToPrivatePurge(docId, doc.contentGeneration, doc.contentSha256)
            } else {
                // A1: bind the purge to the exact bytes that were encrypted. A document that
                // changed while the entry was built is never moved out of the Library; keeping
                // the plaintext is the only safe choice when the revision cannot be proved.
                if (!rasterSourceMatches(src, manifest)) {
                    return@synchronized AddResult(manifest.toEntry(), false)
                }
                repo.moveRasterOriginalToVaultPendingPurge(docId, manifest.files.associate { it.rel to it.size to it.sha })
            }
            if (!moved) {
                return@synchronized AddResult(manifest.toEntry(), false)
            }
            // Fault name kept so existing process-death recovery tests still
            // exercise the window between the move and the purge.
            OpFaults.at("vault:trashed")
            val purgeComplete = if (digital) {
                repo.purgeVaultPendingOriginal(digitalPurgeName(docId))
            } else {
                repo.purgeVaultPendingOriginal(docId)
            }
            if (purgeComplete) clearCompletedAdd(docId)
            if (digital) repo.dropDigitalDerivedCaches(docId)
            AddResult(manifest.toEntry(), purgeComplete)
        } catch (e: Exception) {
            if (!published) {
                staging.deleteRecursively()
                File(vaultDir, "$ADDING_PREFIX$docId").delete()
            }
            // Published: keep the verified entry and the durable marker. recover()
            // finishes moving/purging the plaintext original; never drop the only
            // authority to clean it up.
            throw e
        }
    }

    /**
     * Direct import of a private staged PDF into the Vault. The digital authority is assembled
     * in a private cache folder, verified, encrypted into the Vault and published; no library
     * document is ever created and every plaintext staging file is deleted before returning.
     * The caller owns [source] (an import's own private staging copy) and the feature gate.
     */
    fun importStagedDigital(
        source: File,
        name: String,
        id: String,
        verify: (File) -> List<PageRef>
    ): Entry = synchronized(LOCK) {
        val key = requireKey()
        requireCompleted()
        if (!DigitalProtection.writesEnabled(context, DigitalProtection.FLAG_VAULT)) {
            throw IOException("The digital Vault is not enabled")
        }
        if (!isSafeEntryId(id) || name.isBlank() || name.length > 512 || '\n' in name || '\r' in name) {
            throw IOException("Invalid Vault import")
        }
        if (!source.isFile || source.length() !in 1..DigitalStorage.MAX_PDF_BYTES) {
            throw IOException("The staged PDF is unavailable")
        }
        if (File(vaultDir, id).exists()) throw IllegalStateException("This document is already in the Vault")
        if (repo.digitalIdReserved(id, ignoreStage = true)) throw IllegalStateException("This name is not available")
        if (!vaultDir.mkdirs() && !vaultDir.isDirectory) throw IOException("Could not open the Vault folder")

        val work = containedFile(context.cacheDir, "vault_import/${UUID.randomUUID()}")
        val docDir = File(work, "doc")
        val stage = File(vaultDir, "$STAGING_PREFIX$id-${UUID.randomUUID().toString().take(8)}")
        var published = false
        try {
            if (!docDir.mkdirs() || !stage.mkdirs()) throw IOException("Could not prepare the Vault import")
            val doc = DigitalStorage(context).writeVerified(
                docDir, source, name, UUID.randomUUID().toString(),
                copyPdf = { src: File, dest: File ->
                    val pdf = File(dest, DigitalStorage.PDF)
                    if (pdf.exists()) throw IOException("Digital staging PDF already exists")
                    Durable.copyFile(src, pdf)
                },
                verify = verify
            )
            OpFaults.at("vault:import:assembled")
            val records = docDir.listFiles().orEmpty().sortedBy { it.name }.mapIndexed { index, file ->
                val stored = "f%04d.enc".format(index)
                val digest = Sha256.of(file)
                VaultCrypto.encryptFile(file, File(stage, stored), key)
                FileRecord(file.name, stored, file.length(), digest)
            }
            val manifest = Manifest(
                id = id,
                name = name,
                createdAt = doc.createdAt,
                addedAt = System.currentTimeMillis(),
                pageCount = doc.pageCount,
                pdf = DigitalStorage.PDF,
                files = records,
                kind = KIND_DIGITAL,
                locked = false,
                pdfSha256 = records.firstOrNull { it.rel == DigitalStorage.PDF }?.sha,
                pageManifestSha256 = records.firstOrNull { it.rel == DigitalStorage.PAGES }?.sha
            )
            validateManifest(manifest)
            writeManifest(stage, manifest, key)
            OpFaults.at("vault:import:encrypted")
            verifyEntry(stage, manifest, key)
            OpFaults.at("vault:import:verified")
            val target = containedFile(vaultDir, id)
            if (target.exists()) throw IllegalStateException("This document is already in the Vault")
            if (!stage.renameTo(target)) throw IOException("Could not add this document to the Vault")
            published = true
            Durable.syncDir(vaultDir)
            OpFaults.at("vault:import:published")
            manifest.toEntry()
        } finally {
            // The plaintext assembly is never authority: encrypted or gone.
            work.deleteRecursively()
            if (!published) stage.deleteRecursively()
        }
    }

    /** Full Backup preflight: is this staged entry a digital authority under [key]? */
    internal fun entryIsDigital(entryDir: File, key: ByteArray): Boolean =
        readManifest(entryDir, key).digital

    /**
     * W7b-7: how many Vault entries are digital, or null when a locked Vault cannot tell.
     * Full Backup must use the v3 container whenever a digital entry may be inside.
     */
    internal fun digitalEntryCountOrUnknown(): Int? {
        if (!isSetUp()) return 0
        val dirs = entryDirs()
        if (dirs.isEmpty()) return 0
        val key = VaultSession.keyOrNull() ?: return null
        return dirs.count { dir -> runCatching { readManifest(dir, key) }.getOrNull()?.digital == true }
    }

    /**
     * W7b-7: an explicit authenticated move-out. The Vault entry is decrypted into a private
     * session, copied into a brand-new digital library id, published through the repository's
     * verified restore transaction, and only then is the encrypted entry removed. A failure
     * leaves the Vault entry untouched.
     */
    fun moveDigitalToLibrary(id: String): ScanDocument = synchronized(LOCK) {
        val key = requireKey()
        requireCompleted()
        val entryDir = containedFile(vaultDir, id)
        val manifest = readManifest(entryDir, key)
        if (!manifest.digital) throw IllegalStateException("This is not a digital Vault entry")
        val marker = File(vaultDir, "$MOVING_PREFIX$id")
        val previous = readMoveMarker(marker)
        val hash = manifest.pdfSha256 ?: throw VaultAuthException("Damaged Vault entry")
        if (previous != null) {
            val already = repo.getDocument(previous.newId)
            if (already?.contentSha256 == hash) {
                removeFromVault(id)
                marker.delete()
                Durable.syncDir(vaultDir)
                return@synchronized already
            }
        }
        val opened = openDocument(id)
        val workRoot = containedFile(context.cacheDir, "vault_move")
        var input: File? = null
        try {
            val newId = previous?.newId ?: run {
                var candidate = UUID.randomUUID().toString().take(8)
                var guard = 0
                while (repo.digitalIdReserved(candidate, ignoreStage = true) && guard++ < 32) {
                    candidate = UUID.randomUUID().toString().take(8)
                }
                if (repo.digitalIdReserved(candidate, ignoreStage = true)) throw IOException("No free library id")
                // A durable move-out receipt: a retry reuses this id and never duplicates.
                Durable.atomicWriteText(marker, "v1\n$id\n$candidate\n$hash\n")
                Durable.syncDir(vaultDir)
                candidate
            }
            val destination = File(workRoot, newId)
            input = destination
            if (!destination.mkdirs()) throw IOException("Could not prepare the move-out")
            opened.dir.listFiles().orEmpty().forEach { file ->
                if (file.name in DigitalStorage.members + DigitalStorage.optionalMembers) {
                    Durable.copyFile(file, File(destination, file.name))
                }
            }
            // The lock record names the old id; bind the moved copy to its new identity.
            val movedLock = File(destination, DigitalStorage.LOCK)
            if (movedLock.isFile) {
                val record = DigitalProtection.readLock(movedLock)
                    ?: throw IOException("The Vault copy's lock record is damaged")
                Durable.atomicWriteText(movedLock, DigitalProtection.encodeLock(record.copy(id = newId)))
            }
            val moved = repo.digitalTransaction.restore(destination.canonicalFile)
            // The published copy is the authority; only now is the encrypted entry removed.
            removeFromVault(id)
            marker.delete()
            Durable.syncDir(vaultDir)
            moved
        } finally {
            input?.deleteRecursively()
            opened.dir.deleteRecursively()
            if (workRoot.list()?.isEmpty() == true) workRoot.delete()
        }
    }

    /** A5: the UI writes this durable receipt after a raster move-back copy is verified. */
    internal fun recordRasterMove(oldId: String, newId: String, pageCount: Int) {
        synchronized(LOCK) {
            Durable.atomicWriteText(
                File(vaultDir, "$MOVING_RASTER_PREFIX$oldId"),
                "v1\n$oldId\n$newId\n$pageCount\n"
            )
            Durable.syncDir(vaultDir)
        }
    }

    /** A5: the move-back completed; the retry receipt and its review journal are done. */
    internal fun clearRasterMove(oldId: String) {
        synchronized(LOCK) {
            File(vaultDir, "$MOVING_RASTER_PREFIX$oldId").delete()
            Durable.syncDir(vaultDir)
            rasterReviewDir(oldId).deleteRecursively()
        }
    }

    /** A5: stable save journal for one raster move-back; a retry reuses its target id. */
    internal fun rasterMoveReviewDir(oldId: String): File = rasterReviewDir(oldId)

    private data class MoveMarker(val oldId: String, val newId: String, val hash: String)

    private fun readMoveMarker(marker: File): MoveMarker? = runCatching {
        if (!marker.isFile || marker.length() !in 1..512L) return@runCatching null
        val lines = marker.readLines()
        if (lines.size != 4 || lines[0] != "v1") return@runCatching null
        val oldId = lines[1]
        val newId = lines[2]
        val hash = lines[3]
        if (!isSafeEntryId(oldId) || !isSafeEntryId(newId) || !SHA256.matches(hash)) return@runCatching null
        MoveMarker(oldId, newId, hash)
    }.getOrNull()

    private data class RasterMoveMarker(val oldId: String, val newId: String, val pageCount: Int)

    private fun readRasterMoveMarker(marker: File): RasterMoveMarker? = runCatching {
        if (!marker.isFile || marker.length() !in 1..512L) return@runCatching null
        val lines = marker.readLines()
        if (lines.size != 4 || lines[0] != "v1") return@runCatching null
        val oldId = lines[1]
        val newId = lines[2]
        val pages = lines[3].toIntOrNull()?.takeIf { it > 0 } ?: return@runCatching null
        if (!isSafeEntryId(oldId) || !isSafeEntryId(newId)) return@runCatching null
        RasterMoveMarker(oldId, newId, pages)
    }.getOrNull()

    private fun rasterReviewDir(oldId: String): File =
        File(File(context.cacheDir, "vault_move_review"), oldId)

    fun openDocument(id: String): Opened = synchronized(LOCK) {
        val key = requireKey()
        requireCompleted()
        if (!isSafeEntryId(id)) throw VaultAuthException("Damaged Vault entry")
        val entryDir = containedFile(vaultDir, id)
        if (!entryDir.isDirectory) throw IOException("This document is not in the Vault")
        val manifest = readManifest(entryDir, key)
        val pdfMember = manifest.pdf ?: throw VaultAuthException("Damaged Vault entry")
        val sources = resolveEntryFiles(entryDir, manifest)
        val target = containedFile(openDir, id)
        val destinations = manifest.files.map { record ->
            containedFile(target, "${record.rel}.part")
            containedFile(target, record.rel)
        }
        val pdf = containedFile(target, pdfMember)
        target.deleteRecursively()
        if (!target.mkdirs()) throw IOException("Could not open this document")

        try {
            manifest.files.forEachIndexed { index, record ->
                val dest = destinations[index]
                dest.parentFile?.mkdirs()
                VaultCrypto.decryptFile(sources[index], dest, key, record.size)
                if (Sha256.of(dest) != record.sha) {
                    throw VaultAuthException("The Vault copy does not match the original")
                }
            }
            if (manifest.digital) {
                // W7b-7: a digital authority must still be internally consistent after the
                // Vault layer is removed: meta/pages bind the canonical digest, the declared
                // lock state matches the PDF's own encryption, and the lock record names both.
                verifyDigitalPlain(target, manifest)
            }
        } catch (t: Throwable) {
            target.deleteRecursively()
            throw t
        }

        val pageFiles = manifest.files
            .filter { it.rel.startsWith("page_") && it.rel.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png") }
            .map { containedFile(target, it.rel) }
            .sortedWith(PageOrder.comparator)
        Opened(id = id, name = manifest.name, dir = target, pageFiles = pageFiles, pdfFile = pdf,
            digital = manifest.digital, locked = manifest.locked)
    }

    /**
     * Removes the encrypted entry. SEC2 N1: the plaintext original may still be
     * in the private purge area when an earlier purge failed. Finish that cleanup
     * here; if it fails too, the folder itself is the durable authority and the
     * independent startup sweep retries it. Never drop the marker before both
     * copies are gone.
     */
    fun removeFromVault(id: String) = synchronized(LOCK) {
        requireKey()
        requireCompleted()
        val entry = entryDir(id)
        if (entry.exists() && !entry.deleteRecursively()) throw IOException("Could not remove the Vault entry")
        File(openDir, id).deleteRecursively()
        // A digital add keeps its plaintext original in the private purge area.
        repo.purgeVaultPendingOriginal(digitalPurgeName(id))
        val purged = repo.purgeVaultPendingOriginal(id)
        if (purged) File(vaultDir, "$ADDING_PREFIX$id").delete()
    }

    // ------------------------------------------------------------------
    // Legacy PIN migration
    // ------------------------------------------------------------------

    /**
     * One confirmed migration: the old 4-digit PIN is verified by the caller, then every
     * legacy vault-flagged document is encrypted into the new Vault. A failure puts the
     * document back in the legacy vault list, never loses it.
     */
    fun migrateLegacyVault(): Int = synchronized(LOCK) {
        requireKey()
        // Review H1: a migration is one-way. It never runs while the one-time code's
        // four-character check is still owed, on the manual path or the automatic one.
        requireCompleted()
        var moved = 0
        repo.listVaultDocuments().forEach { doc ->
            // A6: never clear the hide flag before the encrypted entry exists. If the process
            // dies mid-add, the document must still be hidden; addDocument's own publish/purge
            // transaction is the only thing that may remove it from the Library.
            try {
                addDocument(doc.id)
                moved++
            } catch (e: Exception) {
                if (repo.getDocument(doc.id) != null) repo.setVaulted(doc.id, true)
                throw e
            }
        }
        moved
    }

    /**
     * A Full Backup restored while this Vault was locked keeps the restored legacy-PIN documents
     * flagged and hidden on purpose: they were hidden by the user, so showing them in the open
     * library would be worse than waiting. This runs after every successful unlock and moves them
     * in through [migrateLegacyVault], so the restore sheet's promise ("will move into your Vault
     * the next time you open it") holds. A phone that still has the old PIN is left to its legacy
     * Vault screen, and a failure leaves the flags for the next unlock.
     */
    private fun migrateRestoredLegacy() {
        // Review H1: restored legacy files stay hidden until the current recovery code's check
        // has passed; a silent migration here would run without the user's acknowledgement.
        if (isConfirmationPending()) return
        if (hasLegacyPin()) return
        if (repo.listVaultDocuments().isEmpty()) return
        runCatching { migrateLegacyVault() }
    }

    // ------------------------------------------------------------------
    // Backup / restore, startup recovery
    // ------------------------------------------------------------------

    /** Writes a `.swvault` file: encrypted entries plus the key wrapped by the recovery code. */
    fun exportBackup(dest: File): File = synchronized(LOCK) {
        if (!isSetUp()) throw IllegalStateException("Set up the Vault first")
        requireCompleted()
        val key = requireKey()
        val recovery = VaultControlBlobs.read(File(vaultDir, RECOVERY_FILE), VaultControlBlobs.MAX_WRAP_BYTES)
        // Remembered PDF passwords travel with the backup (still encrypted under the vault key).
        val extras = listOf(File(vaultDir, VaultPasswords.FILE_NAME)).filter { it.isFile }
        val dirs = entryDirs()
        // A digital entry can only be labelled with the key; without it the archive would
        // claim to be a plain raster Vault that an older reader could try to open.
        val digitalIds = dirs.mapNotNull { dir ->
            readManifest(dir, key).takeIf { it.digital }?.id
        }
        VaultBackup.write(dest, recovery, dirs, extras, digitalIds) { extracted ->
            // A3: the staged readback must authenticate every member and the key, not just
            // parse the framing. A provider/disk fault that changed a byte fails here.
            val manifest = readManifest(extracted, key)
            if (manifest.id != extracted.name) throw VaultAuthException("Damaged Vault backup")
            verifyEntry(extracted, manifest, key, adopting = true)
        }
        dest
    }

    /**
     * Restores a backup on this phone with the recovery code alone. It leaves the Vault
     * unlocked so the user can set a new passcode; no old passcode or Keystore key is needed.
     */
    fun importBackup(src: File, recoveryCode: String): List<Entry> = synchronized(LOCK) {
        if (!VaultCrypto.isRecoveryCode(recoveryCode)) throw VaultAuthException("That recovery code is not valid")
        if (isConfirmationPending()) throw VaultPendingException()
        if (entryDirs().isNotEmpty()) throw IllegalStateException("This Vault already has files in it")

        vaultDir.mkdirs()
        val staging = File(vaultDir, "$RESTORE_PREFIX${UUID.randomUUID().toString().take(8)}")
        var importKey: ByteArray? = null
        try {
            val contents = VaultBackup.extract(src, staging)
            val key = VaultKeyWrap.open(contents.recoveryBlob, VaultCrypto.normalizeRecoveryCode(recoveryCode))
            importKey = key

            val verified = contents.entryIds.map { id ->
                val dir = containedFile(staging, id)
                val manifest = readManifest(dir, key)
                verifyEntry(dir, manifest, key, adopting = true)
                manifest
            }
            // W7b-7: a digital entry needs the v3 container that names it. A v1/v2 archive
            // cannot have carried one, so refusing here is the downgrade proof: an old
            // archive never adopts a new authority, and nothing is published.
            val digitalIds = verified.filter { it.digital }.map { it.id }.toSet()
            if (contents.version < VaultBackup.VERSION_WITH_DIGITAL && digitalIds.isNotEmpty()) {
                throw VaultAuthException("This backup is too old for a digital Vault entry")
            }
            if (digitalIds != contents.digitalIds.toSet()) {
                throw VaultAuthException("Damaged Vault backup")
            }
            // The remembered passwords are encrypted with the same key: prove they open before
            // publishing them, so a damaged blob fails the restore instead of the first unlock.
            contents.extras.forEach { extra ->
                if (extra.name == VaultPasswords.FILE_NAME) VaultPasswords.verifyFile(extra, key)
            }

            // A4: commit the key before any entry. Then every entry that lands in vaultDir is
            // readable at the instant it appears, and a kill can only leave a key plus a subset
            // of readable entries (the archive still holds the rest). The journal names the
            // private staging so startup can dispose of it after a kill.
            val recoveryFile = File(vaultDir, RECOVERY_FILE)
            val oldRecovery = recoveryFile.takeIf { it.isFile }?.let {
                VaultControlBlobs.read(it, VaultControlBlobs.MAX_WRAP_BYTES)
            }
            val passwordsFile = File(vaultDir, VaultPasswords.FILE_NAME)
            val oldPasswords = passwordsFile.takeIf { it.isFile }?.let {
                VaultControlBlobs.read(it, VaultControlBlobs.MAX_PASSWORD_BYTES)
            }
            val oldRecoveryPart = File(vaultDir, "$RESTORING_FILE.old")
            val oldPasswordsPart = File(vaultDir, "$RESTORING_FILE.passwords")
            oldRecovery?.let { Durable.atomicWrite(oldRecoveryPart, it) }
            oldPasswords?.let { Durable.atomicWrite(oldPasswordsPart, it) }
            Durable.atomicWriteText(File(vaultDir, RESTORING_FILE), "v1\n${staging.name}\n")
            Durable.syncDir(vaultDir)

            val moved = ArrayList<File>()
            try {
                Durable.atomicWrite(recoveryFile, contents.recoveryBlob)
                Durable.syncDir(vaultDir)
                OpFaults.at("vault:restore:key_written")
                verified.forEach { manifest ->
                    val from = containedFile(staging, manifest.id)
                    val to = containedFile(vaultDir, manifest.id)
                    if (to.exists()) throw IOException("This document is already in the Vault")
                    if (!from.renameTo(to)) throw IOException("Could not restore this document")
                    moved += to
                    OpFaults.at("vault:restore:entry_moved")
                }
                contents.extras.forEach { extra ->
                    val to = containedFile(vaultDir, extra.name)
                    if (extra.name == VaultPasswords.FILE_NAME) {
                        Durable.atomicWrite(to, VaultControlBlobs.read(extra, VaultControlBlobs.MAX_PASSWORD_BYTES))
                    } else if (!extra.renameTo(to)) {
                        throw IOException("Could not restore the Vault settings")
                    }
                }
                // R02 NEW-1: a local passwords.bin is sealed by the OLD key. A v1 backup has no
                // extras, so it would survive and break every later save/get. Drop it only now,
                // after the new key is published: a restore that fails earlier keeps the old
                // Vault's remembered passwords intact.
                if (contents.extras.none { it.name == VaultPasswords.FILE_NAME }) {
                    passwordsFile.delete()
                }
                // R02 F1: every local wrap holds the OLD key. A stale keystore.bin would let a
                // later fingerprint unlock open the old key over the restored entries, so drop
                // it (and any half-written sibling) with the passcode wrap, as FullBackup does.
                listOf(PASSCODE_FILE, KEYSTORE_FILE).forEach { name ->
                    File(vaultDir, name).delete()
                    File(vaultDir, "$name.tmp").delete()
                }
                OpFaults.at("vault:restore:before_commit")
                File(vaultDir, RESTORING_FILE).delete()
                oldRecoveryPart.delete()
                oldPasswordsPart.delete()
                Durable.syncDir(vaultDir)
            } catch (e: Exception) {
                moved.forEach { it.deleteRecursively() }
                // Put the previous empty-Vault wraps back exactly where they were; a failed
                // restore must not change this phone's Vault identity.
                if (oldRecovery != null) Durable.atomicWrite(recoveryFile, oldRecovery) else recoveryFile.delete()
                if (oldPasswords != null) Durable.atomicWrite(passwordsFile, oldPasswords) else passwordsFile.delete()
                File(vaultDir, RESTORING_FILE).delete()
                oldRecoveryPart.delete()
                oldPasswordsPart.delete()
                Durable.syncDir(vaultDir)
                throw e
            }

            // R02 F2: the user just typed this Vault's recovery code, so a marker left by an
            // interrupted setup is not owed any more (as FullBackup's adoption does). Fail closed:
            // markConfirmationPassed throws if the marker cannot be cleared.
            markConfirmationPassed()
            VaultSession.open(key)
            listEntries()
        } finally {
            // SEC2 LOW: the session copied this key; the caller's unwrapped
            // array is done and must not linger after a failed import either.
            importKey?.fill(0)
            importKeyWipeProbe?.invoke()
            staging.deleteRecursively()
        }
    }

    /**
     * Startup recovery, safe while locked:
     *  - drops abandoned staging folders;
     *  - finishes only locally marked adds whose published encrypted files are complete;
     *  - wipes decrypted cache copies while the Vault is locked.
     */
    fun recover() = synchronized(LOCK) {
        if (!isUnlocked()) openDir.deleteRecursively()
        // A4: finish/clean an interrupted .swvault restore. The key is written before any
        // entry, so a journal with a key means every moved entry is readable; without a key no
        // entry should have moved. Either way the private staging is disposable.
        finishRestoreJournal()
        // W7b-7/A4: per-entry adoption receipts. Full Backup installs recovery.bin FIRST, then
        // writes one receipt per entry immediately before its rename. With a usable key the
        // entry stays; without one it is removed (and only then, because the receipt proves it
        // was an adopted copy, not a pre-existing entry).
        val keyUsable = recoveryKeyUsable()
        vaultDir.listFiles { f -> f.isFile && f.name.startsWith(ADOPTING_ONE_PREFIX) }?.forEach { receipt ->
            val id = receipt.name.removePrefix(ADOPTING_ONE_PREFIX)
            if (!keyUsable && isSafeEntryId(id)) File(vaultDir, id).deleteRecursively()
            receipt.delete()
        }
        // The old all-IDs receipt had no per-entry ownership. It never authorizes deletion;
        // dropping it without touching entries can at worst leave an unreadable adopted copy,
        // which is preferable to deleting a pre-existing one.
        File(vaultDir, ".adopting").delete()
        vaultDir.listFiles()?.forEach { f ->
            if (f.isDirectory && (f.name.startsWith(STAGING_PREFIX) || f.name.startsWith(RESTORE_PREFIX))) {
                f.deleteRecursively()
            }
        }
        // SEC2 R3 LOW: pending plaintext is locally owned even when this Vault
        // was never set up (or was wiped). Sweep it before any early return.
        sweepPendingPurges()
        if (!isSetUp()) {
            // An interrupted provisioning transaction: its wraps belong to no Vault and must
            // never shadow a later (or restored) passcode wrap (review MUST-FIX 2).
            clearIncompleteProvisioning()
            return@synchronized
        }

        // S6A: restored/adopted entries and legacy (pre-marker) entries have no deletion
        // authority. A legacy Library original may remain: a privacy leftover is preferable
        // to irreversible data loss while locked and unable to authenticate the manifest.
        vaultDir.listFiles()?.filter { it.isFile && it.name.startsWith(ADDING_PREFIX) }?.forEach { marker ->
            val id = marker.name.removePrefix(ADDING_PREFIX)
            val add = readAddMarker(marker, id)
            if (add == null) {
                // Fail closed permanently; a later restore must not revive stale authority.
                marker.delete()
                return@forEach
            }
            try {
                // A1: a marker is only authority for a replacement that decrypts, hashes and
                // matches the source revision. While locked or on any doubt the plaintext stays.
                val key = VaultSession.keyOrNull() ?: return@forEach
                val entry = containedFile(vaultDir, id)
                if (!entry.isDirectory) return@forEach
                val manifest = readManifest(entry, key)
                if (manifest.id != id) return@forEach
                verifyEntry(entry, manifest, key, adopting = true)
                if (add.kind == "digital") {
                    // W7b-7: a digital marker also binds the exact content revision.
                    val hash = add.sourceHash ?: return@forEach
                    if (manifest.pdfSha256 != hash) return@forEach
                    val live = repo.resolveDocDir(id)
                    if (live != null) {
                        val current = DigitalStorage.read(live) ?: DigitalStorage.verify(live)
                            ?: return@forEach
                        if (current.contentSha256 != hash) return@forEach
                        moveDigitalToPrivatePurge(id, current.contentGeneration, hash)
                    }
                    val digitalGone = repo.purgeVaultPendingOriginal(digitalPurgeName(id))
                    if (digitalGone) {
                        repo.purgeVaultPendingOriginal(id)
                        clearCompletedAdd(id)
                        repo.dropDigitalDerivedCaches(id)
                    }
                    return@forEach
                }
                if (manifest.digital) return@forEach
                // SEC1 1.3.0: an original still in the Library goes straight to the
                // private purge area, never into the ordinary Trash. The move is a CAS on the
                // exact file set/digests the entry was built from.
                val live = repo.resolveDocDir(id)
                if (live != null) {
                    if (!rasterSourceMatches(live, manifest)) return@forEach
                    val moved = repo.moveRasterOriginalToVaultPendingPurge(
                        id, manifest.files.associate { it.rel to it.size to it.sha }
                    )
                    if (!moved) return@forEach
                }
                // Delete only a Trash copy that is byte-identical to the verified entry. A
                // newer/different version in Trash is data and is never removed by recovery.
                repo.listTrash().filter { it.originalId == id }.forEach { item ->
                    val dir = item.document.pdfFile?.parentFile
                    if (dir != null && rasterSourceMatches(dir, manifest)) {
                        runCatching { repo.deleteFromTrash(item.key) }
                    }
                }
                // Only a completed purge clears the durable marker; a partial delete
                // leaves it for the next open to retry.
                val digitalGone = repo.purgeVaultPendingOriginal(digitalPurgeName(id))
                if (digitalGone && repo.purgeVaultPendingOriginal(id)) clearCompletedAdd(id)
                if (digitalGone) repo.dropDigitalDerivedCaches(id)
            } catch (_: Exception) {
                // Keep the local marker so an interrupted purge can be retried.
            }
        }

        // W7b-7: finish an interrupted authenticated move-out. If the new library copy is
        // published and verified, remove the old encrypted entry; otherwise keep both and
        // retry, never duplicate.
        vaultDir.listFiles()?.filter { it.isFile && it.name.startsWith(MOVING_PREFIX) }?.forEach { marker ->
            val move = readMoveMarker(marker) ?: run { marker.delete(); return@forEach }
            val live = repo.getDocument(move.newId)
            if (live?.contentSha256 == move.hash) {
                runCatching {
                    removeFromVault(move.oldId)
                    marker.delete()
                    Durable.syncDir(vaultDir)
                }
            } else if (!File(vaultDir, move.oldId).isDirectory) {
                marker.delete()
            }
        }

        // A5: finish an interrupted raster move-back. The new Library document is already
        // published and verified when its receipt exists; remove the encrypted source and the
        // private review only then. If publication never happened, the Vault entry stays and a
        // retry reuses the same review journal instead of creating a duplicate.
        vaultDir.listFiles { f -> f.isFile && f.name.startsWith(MOVING_RASTER_PREFIX) }?.forEach { receipt ->
            val move = readRasterMoveMarker(receipt)
            val target = move?.let { repo.getDocument(it.newId) }
            if (move == null) {
                receipt.delete()
            } else if (target != null && target.pageCount == move.pageCount) {
                runCatching { removeFromVault(move.oldId) }
                receipt.delete()
                rasterReviewDir(move.oldId).deleteRecursively()
            } else if (!File(vaultDir, move.oldId).isDirectory || target != null) {
                receipt.delete()
            }
        }

        // A marker invalidated above is no longer an owner; sweep again so one
        // startup can finish cleanup after the marker loop.
        sweepPendingPurges()
    }

    /** A4: a `.restoring` journal names the private staging directory of an interrupted restore. */
    private fun finishRestoreJournal() {
        val journal = File(vaultDir, RESTORING_FILE)
        if (!journal.isFile) return
        val stagingName = runCatching { journal.readLines().getOrNull(1) }.getOrNull()
        if (stagingName != null && stagingName.startsWith(RESTORE_PREFIX) &&
            stagingName.none { it == '/' || it == '\\' }
        ) {
            File(vaultDir, stagingName).deleteRecursively()
        }
        val recovery = File(vaultDir, RECOVERY_FILE)
        val oldRecovery = File(vaultDir, "$RESTORING_FILE.old")
        val oldPasswords = File(vaultDir, "$RESTORING_FILE.passwords")
        // The key was written before any entry, so a missing key means this restore had not
        // moved anything yet. Put the previous wraps back rather than leaving a half identity.
        if (!recovery.isFile && oldRecovery.isFile) {
            runCatching {
                Durable.atomicWrite(recovery, VaultControlBlobs.read(oldRecovery, VaultControlBlobs.MAX_WRAP_BYTES))
            }
        }
        val passwords = File(vaultDir, VaultPasswords.FILE_NAME)
        if (!passwords.isFile && oldPasswords.isFile) {
            runCatching {
                Durable.atomicWrite(passwords, VaultControlBlobs.read(oldPasswords, VaultControlBlobs.MAX_PASSWORD_BYTES))
            }
        }
        oldRecovery.delete()
        oldPasswords.delete()
        journal.delete()
        Durable.syncDir(vaultDir)
    }

    /** Structural proof that an adopted entry has a key file that can be parsed at all. */
    private fun recoveryKeyUsable(): Boolean = runCatching {
        val file = File(vaultDir, RECOVERY_FILE)
        file.isFile && file.length() in 1..VaultControlBlobs.MAX_WRAP_BYTES &&
            VaultKeyWrap.isWellFormed(VaultControlBlobs.read(file, VaultControlBlobs.MAX_WRAP_BYTES))
    }.getOrDefault(false)

    /**
     * SEC2 N1/R3: pending plaintext is locally owned. Removing an encrypted
     * entry or losing the .adding marker must never strand it. A still-live
     * add owns its folder; a checked failure leaves it for the next start.
     */
    private fun sweepPendingPurges() {
        // A1: no pending plaintext is purged without an authenticated `.adding` marker. The
        // folder itself is not proof that an encrypted replacement exists; a markerless folder
        // is retained (a private leftover is preferable to deleting the last good copy).
        // Normal adds and the authenticated recovery path purge their own folders explicitly.
    }

    /**
     * A1: true only when [dir] still holds exactly the files that were encrypted into
     * [manifest] — same relative names, no extra/missing files, same lengths and SHA-256.
     * The marker alone proves the entry is complete; this proves the plaintext it is about
     * to replace is still that same revision.
     */
    private fun rasterSourceMatches(dir: File, manifest: Manifest): Boolean {
        if (manifest.digital) return false
        val expected = manifest.files.associateBy { it.rel }
        if (expected.size != manifest.files.size) return false
        val actual = dir.walkTopDown().filter { it.isFile }.toList()
        if (actual.size != expected.size) return false
        return actual.all { file ->
            val rel = file.relativeTo(dir).invariantSeparatorsPath
            val record = expected[rel] ?: return@all false
            file.length() == record.size && Sha256.of(file) == record.sha
        }
    }

    private data class AddMarker(val kind: String, val sourceHash: String?)

    /** Structural + provenance validation; the encrypted bytes are authenticated separately. */
    private fun readAddMarker(marker: File, id: String): AddMarker? = runCatching {
        if (!isSafeEntryId(id) || marker.length() !in 1..(1024L * 1024) ||
            containedFile(vaultDir, marker.name) != marker.absoluteFile
        ) return@runCatching null
        val lines = marker.readLines()
        if (lines.size < 3 || lines[1] != id) return@runCatching null
        var index = 2
        var kind = "raster"
        var sourceHash: String? = null
        if (lines[0] == "v2") {
            if (lines.size < 6 || !lines[2].startsWith("source-kind=")) return@runCatching null
            kind = lines[2].removePrefix("source-kind=")
            if (kind != "digital" || !lines[3].startsWith("source-generation=") ||
                !lines[4].startsWith("source-hash=")
            ) return@runCatching null
            val generation = lines[3].removePrefix("source-generation=")
            if (!DigitalStorage.token(generation)) return@runCatching null
            sourceHash = lines[4].removePrefix("source-hash=").takeIf { SHA256.matches(it) }
                ?: return@runCatching null
            index = 5
        } else if (lines[0] != "v1") return@runCatching null
        val dir = containedFile(vaultDir, id)
        if (!dir.isDirectory) return@runCatching null
        val names = HashSet<String>()
        for (line in lines.drop(index)) {
            val parts = line.split('\t')
            if (parts.size != 2) return@runCatching null
            val name = parts[0]
            if ((name != MANIFEST_FILE && !isSafeStoredName(name)) || !names.add(name)) {
                return@runCatching null
            }
            val size = parts[1].toLongOrNull() ?: return@runCatching null
            val limit = if (name == MANIFEST_FILE) MAX_MANIFEST_BYTES else MAX_RECORD_BYTES
            val file = containedFile(dir, name)
            if (size !in 1..VaultCrypto.encryptedLength(limit) || !file.isFile || file.length() != size) {
                return@runCatching null
            }
        }
        if (MANIFEST_FILE !in names || dir.list()?.toSet() != names) return@runCatching null
        AddMarker(kind, sourceHash)
    }.getOrNull()

    private fun clearCompletedAdd(id: String) {
        if (repo.resolveDocDir(id) == null && repo.listTrash().none { it.originalId == id }) {
            File(vaultDir, "$ADDING_PREFIX$id").delete()
            Durable.syncDir(vaultDir)
        }
    }

    /** W7b-7: a digital add's plaintext original, kept out of the ordinary Trash. */
    private fun digitalPurgeName(id: String): String = ".digital-$id"

    /**
     * Moves a live digital folder into the private Vault purge area by rename (same volume),
     * with both parents fsynced. Never creates a Trash entry and never copies plaintext.
     */
    private fun moveDigitalToPrivatePurge(
        id: String,
        expectedGeneration: String?,
        expectedHash: String?
    ): Boolean = repo.withImportDiscardLock {
        val src = repo.resolveDocDir(id) ?: return@withImportDiscardLock true
        beforePurgeForTests?.invoke(id)
        // CAS: never purge a revision other than the one the encrypted entry was built from.
        val current = DigitalStorage.read(src) ?: DigitalStorage.verify(src)
            ?: throw DigitalProtection.StaleRevision("The Vault source revision is unreadable")
        if (expectedHash != null &&
            (current.contentSha256 != expectedHash || current.contentGeneration != expectedGeneration)
        ) {
            throw DigitalProtection.StaleRevision("The Vault source changed during the add")
        }
        val dest = File(repo.vaultPendingPurgeDir, digitalPurgeName(id))
        if (dest.exists()) return@withImportDiscardLock false
        if (!src.renameTo(dest)) return@withImportDiscardLock false
        src.parentFile?.let { Durable.syncDir(it) }
        dest.parentFile?.let { Durable.syncDir(it) }
        OpFaults.at("vault:digital_moved")
        true
    }

    /** Removes every Vault file and key (used by "remove all" and by restore tests). */
    fun wipeAll() = synchronized(LOCK) {
        VaultSession.close()
        // SEC2 R3 LOW: removing the whole Vault identity must not strand the
        // private pending-purge plaintext from an earlier interrupted add.
        var allPendingPurged = true
        repo.vaultPendingPurgeIds().forEach { id ->
            if (!runCatching { repo.purgeVaultPendingOriginal(id) }.getOrDefault(false)) {
                allPendingPurged = false
            }
        }
        if (allPendingPurged) repo.vaultPendingPurgeDir.deleteRecursively()
        vaultDir.deleteRecursively()
        openDir.deleteRecursively()
        File(context.cacheDir, "vault_verify").deleteRecursively()
        try {
            keys.delete()
        } catch (_: Exception) {
        }
        gate.reset()
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun requireKey(): ByteArray =
        VaultSession.keyOrNull() ?: throw VaultLockedException()

    /**
     * Review H1: the Vault is not usable while its one-time recovery code's four-character
     * check is still owed. Only authentication and code (re)enrollment + confirmation are
     * allowed, so normal use never starts on a code the user may not have written down.
     */
    private fun requireCompleted() {
        if (isConfirmationPending()) throw VaultPendingException()
    }

    private fun requireValidPasscode(passcode: String) {
        require(passcode.length >= MIN_PASSCODE_LENGTH && passcode.all { it.isDigit() }) {
            "The passcode needs at least $MIN_PASSCODE_LENGTH digits"
        }
    }

    /**
     * Deletes the wraps of a setup that never published its "set up" blob. Only when this phone
     * has no Vault: a complete Vault is never touched.
     */
    private fun clearIncompleteProvisioning() {
        if (isSetUp()) return
        listOf(PASSCODE_FILE, KEYSTORE_FILE).forEach { name ->
            File(vaultDir, name).delete()
            File(vaultDir, "$name.tmp").delete()
        }
        // R02 F2: its pending marker belongs to no Vault either. Best effort: the marker only
        // counts while a Vault is set up, and every restore path clears it again on adoption.
        if (Prefs.vaultSetupConfirmPending(context)) Prefs.setVaultSetupConfirmPending(context, false)
    }

    /**
     * Prepares the fingerprint key wrap: an encrypt cipher the prompt must authorize. Called at
     * setup, after an unlock that found no usable key, and after a restore. A per-use auth-bound
     * Keystore key cannot encrypt without a fresh authentication, so the wrap is always created
     * through the prompt ([completeKeystoreWrap]) and never silently.
     */
    fun beginKeystoreWrap(): VaultKeyChallenge = synchronized(LOCK) {
        keys.wrapChallenge(requireKey())
    }

    /** Stores the wrap after the prompt authorized [challenge]; false when it could not be written. */
    fun completeKeystoreWrap(challenge: VaultKeyChallenge): Boolean = synchronized(LOCK) {
        val blob = try {
            challenge.complete()
        } catch (e: Exception) {
            return false
        }
        if (blob.isEmpty()) return false
        return try {
            vaultDir.mkdirs()
            Durable.atomicWrite(File(vaultDir, KEYSTORE_FILE), blob)
            true
        } catch (e: Exception) {
            false
        }
    }
    private fun entryDirs(): List<File> =
        vaultDir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && File(it, MANIFEST_FILE).isFile }
            .orEmpty()
            .sortedByDescending { it.lastModified() }

    /** What happened to one backup entry during [restoreEntryFromBackup]. */
    data class RestoredEntry(val id: String?, val name: String?, val skipped: Boolean)

    /** Check all declared files before Full Backup adopts a staging directory as-is. */
    internal fun validateStagedEntryForAdoption(source: File, oldKey: ByteArray) = synchronized(LOCK) {
        verifyEntry(source, readManifest(source, oldKey), oldKey, adopting = true)
    }

    /**
     * Re-encrypts one Vault entry from a full backup into this phone's Vault.
     *
     * The entry in the backup is encrypted under the backup device's Vault key ([oldKey]).
     * Every file is decrypted with that key and encrypted again with the current key (fresh
     * random IVs per 64 KiB chunk), the manifest is rewritten under the current key, and the
     * result is verified against the recorded sizes and SHA-256 digests with the same check
     * [addDocument] uses before it is renamed into place. Plaintext only exists in
     * `cacheDir/vault_verify`, which [lock] and the cold-start sweep delete.
     *
     * A missing current key throws [VaultLockedException] (the caller unlocks first). An entry
     * whose id already exists is skipped; an entry whose name already exists gets
     * " (restored)".
     */
    fun restoreEntryFromBackup(source: File, oldKey: ByteArray): RestoredEntry = synchronized(LOCK) {
        val key = requireKey()
        val sourceManifest = readManifest(source, oldKey)
        val sources = resolveEntryFiles(source, sourceManifest)
        val target = containedFile(vaultDir, sourceManifest.id)
        if (target.exists()) {
            return RestoredEntry(null, null, true)
        }
        val taken = entryDirs().mapNotNull { dir ->
            runCatching { readManifest(dir, key).name }.getOrNull()
        }
        val name = if (sourceManifest.name in taken) "${sourceManifest.name} (restored)" else sourceManifest.name
        val manifest = sourceManifest.copy(name = name)

        val workRoot = containedFile(context.cacheDir, "vault_verify")
        val work = containedFile(workRoot, UUID.randomUUID().toString())
        val staging = containedFile(vaultDir, "$STAGING_PREFIX${manifest.id}-${UUID.randomUUID().toString().take(8)}")
        val plain = containedFile(work, "plain.bin")
        containedFile(work, "plain.bin.part")
        val destinations = manifest.files.map { record ->
            containedFile(staging, "${record.stored}.part")
            containedFile(staging, record.stored)
        }
        if (!work.mkdirs() || !staging.mkdirs()) {
            work.deleteRecursively()
            staging.deleteRecursively()
            throw IOException("Could not restore this Vault entry")
        }
        var published = false
        try {
            manifest.files.forEachIndexed { index, record ->
                plain.delete()
                VaultCrypto.decryptFile(sources[index], plain, oldKey, record.size)
                if (Sha256.of(plain) != record.sha) {
                    throw VaultAuthException("The backup's Vault entry does not match its manifest")
                }
                VaultCrypto.encryptFile(plain, destinations[index], key)
                plain.delete()
            }
            writeManifest(staging, manifest, key)
            verifyEntry(staging, manifest, key)
            if (!staging.renameTo(target)) throw IOException("Could not restore this Vault entry")
            published = true
            RestoredEntry(manifest.id, manifest.name, false)
        } finally {
            if (!published) staging.deleteRecursively()
            work.deleteRecursively()
        }
    }

    private fun entryDir(id: String): File = File(vaultDir, id)

    private fun resolveEntryFiles(entryDir: File, manifest: Manifest): List<File> =
        manifest.files.map { record ->
            containedFile(entryDir, record.stored).also { file ->
                if (!file.isFile || !VaultCrypto.isEncryptedFileLength(file, record.size)) {
                    throw VaultAuthException("The Vault copy does not match the original")
                }
            }
        }

    private fun verifyEntry(entryDir: File, manifest: Manifest, key: ByteArray, adopting: Boolean = false) {
        val sources = resolveEntryFiles(entryDir, manifest)
        if (adopting) {
            val declared = manifest.files.mapTo(mutableSetOf(MANIFEST_FILE)) { it.stored }
            if (entryDir.list()?.toSet() != declared) throw VaultAuthException("Damaged Vault entry")
        }
        manifest.files.forEachIndexed { index, record ->
            VaultCrypto.verifyFile(sources[index], key, record.size, record.sha)
        }
        if (manifest.digital) verifyDigitalEntry(entryDir, manifest, key)
    }

    /**
     * W7b-7: a digital Vault entry is only adopted when its decrypted authority is coherent —
     * meta and the page manifest bind the exact canonical digest, and the declared lock state
     * matches the PDF's own encryption. A plaintext PDF masquerading as a protected one, or an
     * encrypted one declared plain, is refused before it is published.
     */
    private fun verifyDigitalEntry(entryDir: File, manifest: Manifest, key: ByteArray) {
        val work = containedFile(context.cacheDir, "vault_verify/${UUID.randomUUID()}")
        try {
            if (!work.mkdirs()) throw IOException("Could not verify the Vault entry")
            val byName = manifest.files.associateBy { it.rel }
            val names = mutableListOf(DigitalStorage.PDF, DigitalStorage.META, DigitalStorage.PAGES)
            if (manifest.locked) names += DigitalStorage.LOCK
            for (name in names) {
                val record = byName[name] ?: throw VaultAuthException("Damaged Vault entry")
                VaultCrypto.decryptFile(containedFile(entryDir, record.stored), containedFile(work, name), key, record.size)
            }
            verifyDigitalPlain(work, manifest)
        } catch (e: VaultAuthException) {
            throw e
        } catch (e: Exception) {
            throw VaultAuthException("Damaged Vault entry", e)
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * The decrypted digital members in [dir] must be self-consistent and bind [manifest].
     * [manifest].locked is proven against the canonical trailer, never trusted.
     */
    private fun verifyDigitalPlain(dir: File, manifest: Manifest) {
        val pdf = containedFile(dir, DigitalStorage.PDF)
        val metaFile = containedFile(dir, DigitalStorage.META)
        val pagesFile = containedFile(dir, DigitalStorage.PAGES)
        val pdfRec = manifest.files.firstOrNull { it.rel == DigitalStorage.PDF }
            ?: throw VaultAuthException("Damaged Vault entry")
        val metaRec = manifest.files.firstOrNull { it.rel == DigitalStorage.META }
            ?: throw VaultAuthException("Damaged Vault entry")
        val pagesRec = manifest.files.firstOrNull { it.rel == DigitalStorage.PAGES }
            ?: throw VaultAuthException("Damaged Vault entry")
        if (manifest.pdfSha256 != pdfRec.sha || Sha256.of(pdf) != pdfRec.sha ||
            manifest.pageManifestSha256 != pagesRec.sha || Sha256.of(metaFile) != metaRec.sha ||
            Sha256.of(pagesFile) != pagesRec.sha
        ) {
            throw VaultAuthException("The Vault copy does not match the original")
        }
        if (pdf.length() !in 1..DigitalStorage.MAX_PDF_BYTES ||
            metaFile.length() !in 1..DigitalStorage.MAX_META_BYTES ||
            pagesFile.length() !in 1..DigitalStorage.MAX_MANIFEST_BYTES
        ) throw VaultAuthException("Damaged Vault entry")
        val meta = DigitalStorage.boundedLines(metaFile, DigitalStorage.MAX_META_BYTES)
        if (meta.size < 10) throw VaultAuthException("Damaged Vault entry")
        val fields = meta.drop(3).associate { it.substringBefore('=') to it.substringAfter('=') }
        if (fields["content_kind"] != "digital-v1" || fields["pdf_sha256"] != pdfRec.sha ||
            fields["pdf_pages"] != manifest.pageCount.toString() ||
            fields["page_manifest_sha256"] != pagesRec.sha
        ) throw VaultAuthException("Damaged Vault entry")
        val pages = DigitalStorage.boundedLines(pagesFile, DigitalStorage.MAX_MANIFEST_BYTES)
        if (pages.size != manifest.pageCount + 2 || pages[0] != "scanwhirl-pages-v1" || pages[1] != pdfRec.sha) {
            throw VaultAuthException("Damaged Vault entry")
        }
        val encrypted = PdfProtection.isEncrypted(pdf)
        // An unusable/unknown trailer shape is never "assume unprotected".
        if (encrypted == null || encrypted != manifest.locked) {
            throw VaultAuthException("The Vault copy's protection does not match its record")
        }
        if (manifest.locked) {
            val record = DigitalProtection.readLock(containedFile(dir, DigitalStorage.LOCK))
                ?: throw VaultAuthException("The Vault copy's lock record is damaged")
            if (record.id != manifest.id || record.pdfSha256 != pdfRec.sha) {
                throw VaultAuthException("The Vault copy's lock record does not match its PDF")
            }
        }
    }

    private fun readManifest(entryDir: File, key: ByteArray): Manifest {
        val dir = containedFile(entryDir.absoluteFile.parentFile ?: throw VaultAuthException("Damaged Vault entry"), entryDir.name)
        val blob = containedFile(dir, MANIFEST_FILE)
        if (!blob.isFile || blob.length() !in 1..VaultCrypto.encryptedLength(MAX_MANIFEST_BYTES)) {
            throw VaultAuthException("Damaged Vault entry")
        }
        val encrypted = VaultControlBlobs.read(blob, VaultCrypto.encryptedLength(MAX_MANIFEST_BYTES))
        val plain = VaultCrypto.decryptBytes(encrypted, key)
        if (!VaultCrypto.isEncryptedLength(encrypted.size.toLong(), plain.size.toLong(), encrypted[4].toInt())) {
            throw VaultAuthException("Damaged Vault entry")
        }
        return parseManifest(plain, entryDir.name)
    }

    private fun writeManifest(entryDir: File, manifest: Manifest, key: ByteArray) {
        val bytes = manifest.encode()
        if (bytes.size > MAX_MANIFEST_BYTES) throw VaultAuthException("Damaged Vault entry")
        containedFile(entryDir, "$MANIFEST_FILE.tmp")
        Durable.atomicWrite(containedFile(entryDir, MANIFEST_FILE), VaultCrypto.encryptBytes(bytes, key))
    }

    private fun Manifest.encode(): ByteArray = buildString {
        if (digital) {
            // Version 2 exists only for digital entries. An older build rejects this version
            // before it publishes or deletes anything, so a downgrade cannot touch it.
            appendLine(MANIFEST_VERSION_DIGITAL)
            appendLine("kind\t$kind")
            appendLine("locked\t${if (locked) 1 else 0}")
            appendLine("pdfsha\t${pdfSha256 ?: throw VaultAuthException("Damaged Vault entry")}")
            appendLine("pagesha\t${pageManifestSha256 ?: throw VaultAuthException("Damaged Vault entry")}")
        } else {
            appendLine(MANIFEST_VERSION)
        }
        appendLine("id\t$id")
        appendLine("name\t${b64(name)}")
        appendLine("created\t$createdAt")
        appendLine("added\t$addedAt")
        appendLine("pages\t$pageCount")
        appendLine("pdf\t${b64(pdf ?: PdfProtection.PDF_FILE)}")
        files.forEach { record ->
            appendLine("file\t${b64(record.rel)}\t${record.stored}\t${record.size}\t${record.sha}")
        }
    }.toByteArray(Charsets.UTF_8)

    private fun b64(value: String): String =
        Base64.encodeToString(value.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun parseManifest(bytes: ByteArray, expectedId: String): Manifest {
        if (bytes.size > MAX_MANIFEST_BYTES) throw VaultAuthException("Damaged Vault entry")
        val lines = String(bytes, Charsets.UTF_8).lineSequence().iterator()
        if (!lines.hasNext()) throw VaultAuthException("Unsupported Vault entry")
        val header = lines.next()
        val digital = when (header) {
            MANIFEST_VERSION -> false
            MANIFEST_VERSION_DIGITAL -> true
            else -> throw VaultAuthException("Unsupported Vault entry")
        }
        var id: String? = null
        var name: String? = null
        var created = 0L
        var added = 0L
        var pages = 0
        var pdf: String? = null
        var kind: String? = null
        var locked = false
        var pdfSha: String? = null
        var pageSha: String? = null
        val files = ArrayList<FileRecord>()
        val fields = HashSet<String>()
        lines.forEach { line ->
            if (line.isEmpty()) return@forEach
            val parts = line.split('\t', limit = 6)
            if (parts[0] != "file" && (parts.size != 2 || !fields.add(parts[0]))) {
                throw VaultAuthException("Damaged Vault entry")
            }
            when (parts[0]) {
                "id" -> id = parts.getOrNull(1)
                "name" -> name = parts.getOrNull(1)?.let { decode(it) }
                "created" -> created = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                "added" -> added = parts.getOrNull(1)?.toLongOrNull() ?: 0L
                "pages" -> pages = parts.getOrNull(1)?.toIntOrNull() ?: 0
                "pdf" -> pdf = parts.getOrNull(1)?.let { decode(it) }
                "kind" -> kind = parts.getOrNull(1)
                "locked" -> locked = when (parts.getOrNull(1)) {
                    "1" -> true
                    "0" -> false
                    else -> throw VaultAuthException("Damaged Vault entry")
                }
                "pdfsha" -> pdfSha = parts.getOrNull(1)
                "pagesha" -> pageSha = parts.getOrNull(1)
                "file" -> {
                    if (parts.size != 5 || files.size >= MAX_ENTRY_RECORDS) throw VaultAuthException("Damaged Vault entry")
                    files += FileRecord(
                        rel = decode(parts[1]),
                        stored = parts[2],
                        size = parts[3].toLongOrNull() ?: throw VaultAuthException("Damaged Vault entry"),
                        sha = parts[4]
                    )
                }
            }
        }
        val parsedId = id ?: throw VaultAuthException("Damaged Vault entry")
        if (parsedId != expectedId) throw VaultAuthException("Damaged Vault entry")
        val pdfField = pdf ?: throw VaultAuthException("Damaged Vault entry")
        // V1 writers used ScanRepository's fixed scan.pdf path even for page-only documents.
        // Normalize that one legacy placeholder to absence, never to a usable path.
        val pdfMember = pdfField.takeUnless {
            it == PdfProtection.PDF_FILE && files.none { file -> file.rel == PdfProtection.PDF_FILE }
        }
        if (digital) {
            if (kind != KIND_DIGITAL || pdfSha == null || pageSha == null ||
                !SHA256.matches(pdfSha) || !SHA256.matches(pageSha)
            ) throw VaultAuthException("Damaged Vault entry")
        } else {
            // A v1 raster entry can never smuggle digital identity fields.
            if (kind != null || pdfSha != null || pageSha != null || locked) {
                throw VaultAuthException("Damaged Vault entry")
            }
        }
        return Manifest(
            id = parsedId,
            name = name ?: parsedId,
            createdAt = created,
            addedAt = added,
            pageCount = pages,
            pdf = pdfMember,
            files = files,
            kind = kind ?: KIND_RASTER,
            locked = locked,
            pdfSha256 = pdfSha,
            pageManifestSha256 = pageSha
        ).also(::validateManifest)
    }

    private fun validateManifest(manifest: Manifest) {
        val stored = HashSet<String>()
        val relatives = HashSet<String>()
        val directories = HashSet<String>()
        if (!isSafeEntryId(manifest.id) || manifest.files.size !in 1..MAX_ENTRY_RECORDS) {
            throw VaultAuthException("Damaged Vault entry")
        }
        manifest.files.forEach { record ->
            val segments = record.rel.split('/', limit = 33)
            if (!isSafeStoredName(record.stored) || !stored.add(record.stored.lowercase()) ||
                record.rel.length !in 1..4096 || record.rel.any { it == '\\' || it == ':' || it.code < 32 } ||
                segments.size > 32 || segments.any { it.isEmpty() || it == "." || it == ".." || it.length > 255 } ||
                !relatives.add(record.rel) || record.size !in 0..MAX_RECORD_BYTES || !SHA256.matches(record.sha)
            ) {
                throw VaultAuthException("Damaged Vault entry")
            }
            var slash = record.rel.indexOf('/')
            while (slash != -1) {
                directories.add(record.rel.substring(0, slash))
                slash = record.rel.indexOf('/', slash + 1)
            }
        }
        if (manifest.digital) {
            // A digital authority is exactly these four members; anything else is not adopted.
            val required = setOf(DigitalStorage.PDF, DigitalStorage.META, DigitalStorage.PAGES)
            if (!relatives.containsAll(required)) throw VaultAuthException("Damaged Vault entry")
            if (manifest.files.any { it.rel !in required + DigitalStorage.LOCK }) {
                throw VaultAuthException("Damaged Vault entry")
            }
            val pdf = manifest.files.first { it.rel == DigitalStorage.PDF }
            val meta = manifest.files.first { it.rel == DigitalStorage.META }
            val pages = manifest.files.first { it.rel == DigitalStorage.PAGES }
            val lock = manifest.files.firstOrNull { it.rel == DigitalStorage.LOCK }
            if (manifest.pdf != DigitalStorage.PDF || manifest.pdfSha256 != pdf.sha ||
                manifest.pageManifestSha256 != pages.sha || pdf.size !in 1..DigitalStorage.MAX_PDF_BYTES ||
                meta.size !in 1..DigitalStorage.MAX_META_BYTES ||
                pages.size !in 1..DigitalStorage.MAX_MANIFEST_BYTES ||
                manifest.pageCount !in 1..DigitalStorage.MAX_PAGES ||
                manifest.locked != (lock != null) || (lock != null && lock.size !in 1..4096L)
            ) {
                throw VaultAuthException("Damaged Vault entry")
            }
            return
        }
        val validPdf = manifest.pdf?.let { it in relatives } ?: manifest.files.any {
            '/' !in it.rel && it.size > 0 && (it.rel.endsWith(".jpg", true) || it.rel.endsWith(".jpeg", true))
        }
        if (!validPdf || relatives.any {
                it in directories || "$it.part" in relatives || "$it.part" in directories
            }
        ) {
            throw VaultAuthException("Damaged Vault entry")
        }
    }

    private fun decode(value: String): String = try {
        String(Base64.decode(value, Base64.NO_WRAP), Charsets.UTF_8)
    } catch (e: IllegalArgumentException) {
        throw VaultAuthException("Damaged Vault entry", e)
    }
}

/**
 * The Vault exists but its one-time recovery code has not passed the four-character check yet
 * (review H1). Normal use and every migration wait; authentication and code re-enrollment work.
 */
class VaultPendingException : IllegalStateException("Finish setting up the Vault first")

/**
 * A prepared recovery-code candidate belongs to a different Vault than the one on this phone now
 * (a re-create or a restore happened after it was sealed). It is rejected, never written.
 */
class VaultStaleReplacementException : IllegalStateException("This code belongs to a different Vault")
