package com.scanwhirl.app.store.backup

import android.content.Context
import android.util.Log
import com.scanwhirl.app.BuildConfig
import com.scanwhirl.app.store.DraftStore
import com.scanwhirl.app.store.OcrStore
import com.scanwhirl.app.store.vault.VaultControlBlobs
import com.scanwhirl.app.store.vault.VaultPasswords
import com.scanwhirl.app.R
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.store.vault.VaultAuthException
import com.scanwhirl.app.store.vault.VaultCrypto
import com.scanwhirl.app.store.vault.VaultKeyWrap
import com.scanwhirl.app.store.vault.VaultSession
import com.scanwhirl.app.store.vault.VaultStore
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfProtection
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import com.scanwhirl.app.store.DigitalStorage
import com.scanwhirl.app.store.OpFaults
import com.scanwhirl.app.store.ScanRepository
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * Full Backup 2.0: one encrypted file with the whole app.
 *
 * The `.swvault` container only carries the Vault. This one carries the library (pages, PDFs,
 * OCR text and geometry, metadata, drafts), the Vault (still encrypted under the Vault key), the
 * signatures and stamps, and the settings. It is a versioned AES-256-GCM container written by
 * [VaultCrypto]'s chunked format, so it streams: a 2000-page library costs 64 KiB of memory, not
 * 2 GB.
 *
 * Layout:
 * ```
 * "SWFULLB1" | byte version | byte wrap (1 password, 2 recovery code)
 *            | int pbkdf2 iterations | byte salt length | salt
 *            | VaultCrypto chunked AES-256-GCM stream
 * ```
 * Inside the encrypted stream, one entry after another:
 * ```
 * byte 1 | UTF path | long size | size bytes          (path uses '/' and is validated on read)
 * byte 0                                              (end)
 * ```
 * Entries: `manifest.json`, `documents/<id>/...`, `signatures/...`, `stamps/...`, `drafts/...`,
 * `vault2/...` (the keystore wrap is skipped: the key lives in this phone's Keystore),
 * `settings.json`.
 *
 * The secret is either a backup password (>= [MIN_PASSWORD] characters) or the Vault recovery
 * code; the header records which, so restore asks for the right one without guessing.
 */
class FullBackup(
    private val context: Context,
    /** Injected by tests; the app uses the real one so entries land in this phone's Vault. */
    vaultOverride: VaultStore? = null,
    private val restoreLimits: RestoreLimits = RestoreLimits()
) {

    /** Resource limits, not format limits. Overrides make small deterministic refusal tests possible. */
    data class RestoreLimits(
        val maxBytes: Long = MAX_ARCHIVE_BYTES,
        val maxEntries: Int = 200_000,
        val maxDepth: Int = 8,
        val space: (File) -> Long = com.scanwhirl.app.util.BoundedCopy::availableSpace,
        val checkCancelled: () -> Unit = {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Restore cancelled")
        }
    )

    private val vault: VaultStore by lazy {
        vaultOverride ?: run {
            val app = context.applicationContext as? ScanWhirlApp
            VaultStore(context, app?.repository ?: com.scanwhirl.app.store.ScanRepository(context))
        }
    }

    enum class Wrap { PASSWORD, RECOVERY_CODE }

    data class Header(
        val wrap: Wrap,
        val iterations: Int,
        val salt: ByteArray,
        /** True when the archive carries the backup Vault's key, so entries can be re-encrypted. */
        val hasVaultKey: Boolean,
        val version: Int = 2
    )

    data class Report(
        val documents: Int,
        val vaultEntries: Int,
        val vaultReencrypted: Int,
        val extras: Int,
        val vaultLocked: Boolean,
        /**
         * Plain sentences for the user, shown after the counts. A write fills this when
         * something could not be included (today: the Vault during a pending setup), a restore
         * when part of the archive had to wait or was left out.
         */
        val warnings: List<String>,
        /** Documents whose id was already on this phone. They really were left alone. */
        val docsAlreadyHere: Int = 0,
        /** Vault entries that were already in this phone's Vault and were not touched. */
        val vaultAlreadyHere: Int = 0,
        /** Documents that could not be published (rejected id, failed rename/copy). */
        val docsFailed: Int = 0,
        /** Oversized OCR/draft text entries skipped so consumers never read them whole. */
        val textEntriesSkipped: Int = 0
    ) {
        /**
         * Older callers and tests read this combined number. It now means ONLY documents that
         * were already here: Vault entries and failures have their own honest counters, so a
         * failed document can never be reported as one that was "left alone".
         */
        val skipped: Int get() = docsAlreadyHere
    }

    /** Mutable tally used while publishing, so a mid-way failure can still report what landed. */
    private class ApplyCounters {
        var documents = 0
        var docsAlreadyHere = 0
        var docsFailed = 0
        var vaultEntries = 0
        var vaultReencrypted = 0
        var vaultAlreadyHere = 0
        var extras = 0
        var vaultLocked = false
        var textSkipped = 0
        val warnings = mutableListOf<String>()

        fun toReport() = Report(
            documents = documents,
            vaultEntries = vaultEntries,
            vaultReencrypted = vaultReencrypted,
            extras = extras,
            vaultLocked = vaultLocked,
            warnings = warnings.toList(),
            docsAlreadyHere = docsAlreadyHere,
            vaultAlreadyHere = vaultAlreadyHere,
            docsFailed = docsFailed,
            textEntriesSkipped = textSkipped
        )
    }

    private val docsDir: File get() = File(context.filesDir, "documents")
    private val repo get() = ScanRepository(context)
    private val digital get() = repo.digitalStorage
    private val vaultDir: File get() = File(context.filesDir, "vault2")
    private val sigDir: File get() = File(context.filesDir, "signatures")
    private val stampDir: File get() = File(context.filesDir, "stamps")
    private val draftDir: File get() = File(context.filesDir, "drafts")
    private val prefs get() = context.getSharedPreferences("scanwhirl_prefs", 0)

    // ------------------------------------------------------------------
    // Write
    // ------------------------------------------------------------------

    /**
     * Writes the whole app into [target]. [secret] is either a password (>= 10 characters) or the
     * formatted Vault recovery code; [wrap] says which and is recorded in the header.
     */
    fun write(target: File, secret: String, wrap: Wrap): Report {
        when (wrap) {
            Wrap.PASSWORD -> require(secret.length >= MIN_PASSWORD) {
                "The backup password needs at least $MIN_PASSWORD characters"
            }
            Wrap.RECOVERY_CODE -> require(VaultCrypto.isRecoveryCode(secret)) {
                "That is not a Vault recovery code"
            }
        }
        return withActiveJob { writeWhileActive(target, secret, wrap) }
    }

    private fun writeWhileActive(target: File, secret: String, wrap: Wrap): Report {
        // S4: the low-level writer never replaces an existing archive.
        if (target.exists() && target.length() > 0) throw IOException("The backup file already exists")
        val plain = File(context.cacheDir, "fullbackup-${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            // Review VAULT-F1: a Vault whose one-time recovery code has not passed its check is
            // unlocked by setup(), so it used to export its encrypted files *and* the key that
            // opens them. Whoever could read the archive then needed only the backup password
            // they chose, not the code the owner may not have written down. While pending, the
            // Vault is left out and the report says so; the library still backs up.
            val vaultPending = vault.isConfirmationPending()
            val vaultKey = if (vaultPending) null else vaultKeyFor(secret, wrap)
            val salt = VaultCrypto.newSalt()
            val key = secretKey(secret, wrap, salt, VaultCrypto.PBKDF2_ITERATIONS)
            try {
                val digitalSnapshot = repo.withImportDiscardLock { snapshotDigital() }
                // W7b-7: any Vault entry can be digital (its manifest is encrypted), so any
                // Vault payload forces the v3 container. A locked Vault with entries counts too.
                val vaultHasEntries = runCatching { vault.count() > 0 }.getOrDefault(true)
                val archiveVersion = if (digitalSnapshot.isEmpty() && !vaultHasEntries) 2 else VERSION
                val digitalCount = digitalSnapshot.size
                DataOutputStream(BufferedOutputStream(FileOutputStream(plain), BUFFER)).use { out ->
                    writeEntry(out, "manifest.json", manifest(archiveVersion, digitalCount).toByteArray(Charsets.UTF_8))
                    // Raster and digital payload streaming must never hold repository writer locks.
                    copyTree(out, docsDir, "documents")
                    for (entry in digitalSnapshot) {
                        val prefix = "${DigitalStorage.LIVE}/${entry.dir.name}"
                        writeEntry(out, "$prefix/${DigitalStorage.META}", entry.meta)
                        writeFileEntry(out, "$prefix/${DigitalStorage.PDF}", File(entry.dir, DigitalStorage.PDF), entry.identity.hash)
                        writeFileEntry(out, "$prefix/${DigitalStorage.PAGES}", File(entry.dir, DigitalStorage.PAGES), entry.identity.manifestHash)
                        // W7b-7: the lock record is streamed with its encrypted canonical.
                        entry.lock?.let { bytes ->
                            writeEntry(out, "$prefix/${DigitalStorage.LOCK}", bytes)
                        }
                    }
                    copyTree(out, sigDir, "signatures")
                    copyTree(out, stampDir, "stamps")
                    copyTree(out, draftDir, "drafts")
                    if (!vaultPending) copyVault(out)
                    if (vaultKey != null) writeEntry(out, VAULT_KEY_ENTRY, vaultKey)
                    writeEntry(out, "settings.json", settings().toByteArray(Charsets.UTF_8))
                    out.writeByte(END)
                }
                repo.withImportDiscardLock { checkDigitalSnapshot(digitalSnapshot) }
                target.parentFile?.mkdirs()
                val part = File(target.parentFile, target.name + ".part")
                try {
                    BufferedOutputStream(FileOutputStream(part), BUFFER).use { raw ->
                        val out = DataOutputStream(raw)
                        out.write(MAGIC)
                        out.writeByte(archiveVersion)
                        out.writeByte(wrap.ordinal + 1)
                        out.writeInt(VaultCrypto.PBKDF2_ITERATIONS)
                        out.writeByte(salt.size)
                        out.write(salt)
                        // Version 2: says whether VAULT_KEY_ENTRY is inside, so restore knows
                        // it can merge the Vault without decrypting the whole file first.
                        out.writeByte(if (vaultKey != null) 1 else 0)
                        out.flush()
                        FileInputStream(plain).use { input ->
                            VaultCrypto.encryptStream(input, plain.length(), raw, key)
                        }
                    }
                    Durable.syncFile(part)
                    // Reopen the header before publication: a short or wrong-version write is
                    // never renamed over the chosen target.
                    DataInputStream(part.inputStream().buffered()).use { check ->
                        val magic = ByteArray(MAGIC.size).also { check.readFully(it) }
                        if (!magic.contentEquals(MAGIC) || check.readUnsignedByte() != archiveVersion) {
                            throw IOException("The backup header could not be verified")
                        }
                    }
                    repo.withImportDiscardLock {
                        checkDigitalSnapshot(digitalSnapshot)
                        if (target.exists() && target.length() > 0) throw IOException("The backup file already exists")
                        if (!part.renameTo(target)) throw IOException("Could not write the backup file")
                        Durable.syncDir(target.parentFile)
                    }
                } catch (e: Exception) {
                    // Only our own partial staging is removed; an existing target is untouched.
                    part.delete()
                    throw e
                }
                return Report(
                    documents = countEntries(docsDir) + digitalCount,
                    docsAlreadyHere = 0,
                    vaultEntries = if (vaultPending) 0 else countVaultEntries(),
                    vaultReencrypted = 0,
                    extras = countFiles(sigDir) + countFiles(stampDir) + countFiles(draftDir),
                    vaultLocked = false,
                    warnings = if (vaultPending) {
                        listOf(context.getString(R.string.vault_pending_backup_omitted))
                    } else {
                        emptyList()
                    }
                )
            } finally {
                // SEC1 1.3.0: wipe the derived container key at its final use.
                key.fill(0)
                exportKeyWipeProbe?.invoke()
                vaultKey?.fill(0)
            }
        } finally {
            plain.delete()
        }
    }

    private data class DigitalBackupEntry(
        val dir: File,
        val identity: DigitalStorage.Identity,
        val meta: ByteArray,
        val lock: ByteArray?
    )

    private fun snapshotDigital(): List<DigitalBackupEntry> {
        val root = digital.existingRoot(DigitalStorage.LIVE)
        if (!DigitalStorage.owned(root)) throw IOException("Digital storage unavailable")
        val dirs = root.listFiles().orEmpty().sortedBy { it.name }
        return dirs.map { dir ->
            val doc = DigitalStorage.read(dir)
            val identity = DigitalStorage.identity(dir)
            if (!DigitalStorage.safeId(dir.name) || doc == null || identity == null ||
                File(docsDir, dir.name).exists()) throw IOException("Digital document unavailable for backup")
            // W7b-7: a lock record and an encrypted canonical travel as one unit; a mismatch is
            // a damaged authority and is never backed up as if it were sound.
            val lockFile = File(dir, DigitalStorage.LOCK)
            val lock = lockFile.takeIf { it.isFile }?.let {
                if (!DigitalStorage.owned(it) || it.length() !in 1..4096L) {
                    throw IOException("Digital lock record unavailable for backup")
                }
                it.readBytes()
            }
            if (lock != null) {
                val record = com.scanwhirl.app.util.DigitalProtection.readLock(lockFile)
                if (record == null || record.id != dir.name || record.pdfSha256 != identity.hash ||
                    com.scanwhirl.app.util.PdfProtection.isEncrypted(File(dir, DigitalStorage.PDF)) != true
                ) {
                    throw IOException("Digital lock record does not match its PDF")
                }
            }
            val meta = File(dir, DigitalStorage.META)
            val bytes = DigitalStorage.boundedLines(meta, DigitalStorage.MAX_META_BYTES)
                .joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
            if (DigitalStorage.identity(dir) != identity) throw IOException("Digital document changed during backup snapshot")
            DigitalBackupEntry(dir, identity, bytes, lock)
        }
    }

    private fun checkDigitalSnapshot(snapshot: List<DigitalBackupEntry>) {
        val current = snapshotDigital()
        if (current.size != snapshot.size || current.zip(snapshot).any { (a, b) ->
                a.dir != b.dir || a.identity != b.identity || !a.meta.contentEquals(b.meta) ||
                    (a.lock == null) != (b.lock == null) ||
                    (a.lock != null && !a.lock.contentEquals(b.lock))
            }) throw IOException("Digital library changed during backup")
    }

    /**
     * The key for the outer container. The recovery code is normalised first, so a code typed
     * with or without spaces (and in either case) opens the same file: the device QA found a
     * backup written with the formatted code and a restore that derived from the normalised one,
     * which produced different keys.
     */
    private fun secretKey(secret: String, wrap: Wrap, salt: ByteArray, iterations: Int): ByteArray {
        val normalized = if (wrap == Wrap.RECOVERY_CODE) VaultCrypto.normalizeRecoveryCode(secret) else secret
        return VaultCrypto.deriveKey(normalized, salt, iterations)
    }

    /** Where the UI writes an archive before saving or sharing it (covered by the FileProvider). */
    fun newArchiveFile(): File {
        val dir = File(context.cacheDir, "fullbackup").apply { mkdirs() }
        // B1: minute resolution used to make a second backup in the same minute overwrite the
        // first one's cached .part/.swbackup. Seconds plus a short random suffix keep two
        // "Back up now" runs apart without exposing anything or needing a new permission.
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val unique = UUID.randomUUID().toString().take(6)
        return File(dir, "ScanWhirl-$stamp-$unique.$EXTENSION")
    }

    /**
     * The backup device's Vault key, so a restore can re-encrypt its entries under this phone's
     * key. Available when the Vault is unlocked, or when the backup is protected by the recovery
     * code (which unwraps the same `recovery.bin` the Vault itself uses). A password backup of a
     * locked Vault carries no key: its entries can only go into an empty Vault.
     */
    private fun vaultKeyFor(secret: String, wrap: Wrap): ByteArray? {
        if (!File(vaultDir, "recovery.bin").isFile) return null
        VaultSession.keyOrNull()?.let { return it.copyOf() }
        if (wrap != Wrap.RECOVERY_CODE) return null
        val code = VaultCrypto.normalizeRecoveryCode(secret)
        return runCatching {
            VaultKeyWrap.open(VaultControlBlobs.read(File(vaultDir, "recovery.bin"), VaultControlBlobs.MAX_WRAP_BYTES), code)
        }.getOrNull()
    }

    /** Reads just the plaintext header, to know which secret the file asks for. */
    fun header(file: File): Header {
        DataInputStream(BufferedInputStream(FileInputStream(file), BUFFER)).use { input ->
            val magic = ByteArray(MAGIC.size).also { input.readFully(it) }
            if (!magic.contentEquals(MAGIC)) throw VaultAuthException("Not a ScanWhirl backup file")
            val version = input.readUnsignedByte()
            if (version !in MIN_VERSION..VERSION) throw VaultAuthException("Unsupported backup version")
            val wrap = when (input.readUnsignedByte()) {
                1 -> Wrap.PASSWORD
                2 -> Wrap.RECOVERY_CODE
                else -> throw VaultAuthException("Unsupported backup secret")
            }
            val iterations = input.readInt()
            if (iterations !in 10_000..2_000_000) throw VaultAuthException("Damaged backup header")
            val saltLength = input.readUnsignedByte()
            if (saltLength !in 8..64) throw VaultAuthException("Damaged backup header")
            val salt = ByteArray(saltLength).also { input.readFully(it) }
            val hasVaultKey = if (version >= 2) input.readUnsignedByte() == 1 else false
            return Header(wrap, iterations, salt, hasVaultKey, version)
        }
    }

    // ------------------------------------------------------------------
    // Restore
    // ------------------------------------------------------------------

    /**
     * Restores everything in [source] into the app, merging instead of overwriting:
     * a document whose id already exists is skipped, a document whose *name* already exists is
     * restored under a new id as "<name> (restored)", Vault entries only go in when this phone's
     * Vault is not set up yet (a different Vault key cannot be merged), and extra files
     * (signatures, stamps, drafts) are added only when missing. Nothing is published until the
     * whole file decrypted: a wrong secret or a corrupted byte throws [VaultAuthException] and
     * leaves the library untouched.
     */
    fun restore(source: File, secret: String): Report {
        val header = header(source)
        val expected = when (header.wrap) {
            Wrap.PASSWORD -> secret.length >= MIN_PASSWORD
            Wrap.RECOVERY_CODE -> VaultCrypto.isRecoveryCode(secret)
        }
        if (!expected) {
            throw VaultAuthException(
                if (header.wrap == Wrap.PASSWORD) "This backup needs its password"
                else "This backup needs the Vault recovery code"
            )
        }
        return withActiveJob { restoreWhileActive(source, secret, header) }
    }

    private fun restoreWhileActive(source: File, secret: String, header: Header): Report {
        val key = secretKey(secret, header.wrap, header.salt, header.iterations)
        val plain = File(context.cacheDir, "restore-${UUID.randomUUID().toString().take(8)}.tmp")
        val staging = File(context.cacheDir, "restore-${UUID.randomUUID().toString().take(8)}")
        try {
            // Decrypt the whole container first: a bad tag fails before any file is touched.
            BufferedInputStream(FileInputStream(source), BUFFER).use { file ->
                DataInputStream(file).use { input ->
                    val magic = ByteArray(MAGIC.size).also { input.readFully(it) }
                    if (!magic.contentEquals(MAGIC)) throw VaultAuthException("Not a ScanWhirl backup file")
                    val version = input.readUnsignedByte()
                    if (version != header.version) throw VaultAuthException("Backup header changed")
                    input.readUnsignedByte()
                    input.readInt()
                    val saltLength = input.readUnsignedByte()
                    var skip = saltLength.toLong()
                    while (skip > 0) {
                        val skipped = input.skip(skip)
                        if (skipped <= 0) throw VaultAuthException("Damaged backup header")
                        skip -= skipped
                    }
                    if (version >= 2) input.readUnsignedByte()
                    val budget = BackupRestoreBudget(context, context.cacheDir, restoreLimits)
                    BufferedOutputStream(FileOutputStream(plain), BUFFER).use { out ->
                        // Authentication still finishes before replay/publication, but an attacker
                        // cannot grow this plaintext scratch file beyond the running budget.
                        try {
                            VaultCrypto.decryptStream(file, budget.output(out), key)
                        } catch (error: VaultAuthException) {
                            // Crypto deliberately wraps IO failures. Preserve our resource refusal
                            // so the person hears "free space/limits", not "wrong password".
                            val cause = error.cause
                            if (cause is BackupResourceException) throw cause
                            throw error
                        }
                    }
                }
            }
            val skippedText = replay(plain, staging)
            val digitalStage = staging.resolve(DigitalStorage.LIVE)
            if (header.version == VERSION || digitalStage.exists()) {
                // v1/v2 archives must never be interpreted as carrying a new authority.
                val manifestFile = staging.resolve("manifest.json")
                val format = runCatching { JSONObject(readBoundedText(manifestFile, MAX_SETTINGS_BYTES)).getInt("format") }.getOrNull()
                // A v3 archive may carry only digital Vault entries, so a missing live digital
                // root is valid; a v1/v2 archive with that root is not.
                if (header.version != VERSION || format != VERSION || (digitalStage.exists() && !digitalStage.isDirectory))
                    throw VaultAuthException("Invalid digital backup format")
                val rasterIds = staging.resolve("documents").list().orEmpty().toSet()
                if (digitalStage.list().orEmpty().any { it in rasterIds })
                    throw VaultAuthException("Conflicting digital backup identity")
            }
            val oldVaultKey = staging.resolve(VAULT_KEY_ENTRY).takeIf { it.isFile }?.let {
                if (it.length() != 32L) throw VaultAuthException("Damaged backup key")
                ByteArray(32).also { bytes -> DataInputStream(it.inputStream()).use { input -> input.readFully(bytes) } }
            }
            staging.resolve(VAULT_KEY_ENTRY).delete()
            // W7b-7: an old-framed archive must never carry a digital Vault payload. Authenticate
            // the staged manifests and refuse before documents/settings are applied.
            val stagedVault = staging.resolve("vault2")
            if (header.version < VERSION && oldVaultKey != null && stagedVault.isDirectory) {
                val digitalVault = stagedVault.listFiles().orEmpty().any { dir ->
                    dir.isDirectory && !dir.name.startsWith(".") && runCatching {
                        vault.entryIsDigital(dir, oldVaultKey)
                    }.getOrDefault(true)
                }
                if (digitalVault) throw VaultAuthException("This backup is too old for a digital Vault entry")
            }
            val counters = ApplyCounters()
            counters.textSkipped = skippedText
            if (skippedText > 0) {
                counters.warnings.add(quantity(R.plurals.backup_restore_text_skipped, skippedText))
            }
            try {
                restoreLimits.checkCancelled()
                return applyStaging(staging, oldVaultKey, counters)
            } catch (cancelled: java.io.InterruptedIOException) {
                // A cancellation before anything was published keeps its old behaviour. After
                // publication it must not claim the file was bad: report what really landed.
                if (counters.documents == 0 && counters.docsAlreadyHere == 0 && counters.docsFailed == 0) {
                    throw cancelled
                }
                counters.warnings.add(context.getString(R.string.b1_restore_partial))
                return counters.toReport()
            } catch (error: Exception) {
                // The archive was authenticated and replayed before publishing began. A failure
                // here (for example a full disk) can leave documents already in the library, so
                // report what really landed instead of throwing and letting the UI say
                // "Nothing was restored". No exception text is shown to the person.
                Log.w(TAG, "restore publish failed")
                counters.warnings.add(context.getString(R.string.b1_restore_partial))
                return counters.toReport()
            } finally {
                oldVaultKey?.fill(0)
            }
        } finally {
            key.fill(0)
            plain.delete()
            staging.deleteRecursively()
        }
    }

    /** True when this backup can merge Vault entries but this phone's Vault is locked. */
    fun needsVaultUnlock(file: File): Boolean =
        header(file).hasVaultKey && vault.isSetUp() && !vault.isUnlocked() &&
            // A pending Vault defers the merge anyway (VAULT-F1): asking to unlock it first
            // would open the Vault screen and change nothing.
            !vault.isConfirmationPending()

    /** Number of days since the last backup, or null when none was ever made. */
    fun daysSinceLastBackup(now: Long = System.currentTimeMillis()): Long? {        val last = prefs.getLong(PREF_LAST_BACKUP, 0L)
        if (last <= 0L) return null
        return ((now - last) / 86_400_000L).coerceAtLeast(0L)
    }

    fun markBackedUp(now: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(PREF_LAST_BACKUP, now).apply()
    }

    // ------------------------------------------------------------------
    // Archive internals
    // ------------------------------------------------------------------

    private fun manifest(version: Int, digitalCount: Int): String = JSONObject().apply {
        put("app", "ScanWhirl")
        put("format", version)
        put("createdAt", System.currentTimeMillis())
        put("appVersion", BuildConfig.VERSION_NAME)
        put("documents", (docsDir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.size ?: 0) + digitalCount)
    }.toString()

    // Only portable user choices from Prefs, with the same types on both sides. Entitlement,
    // billing, Vault/security policy, QA flags, local URIs and internal markers are device-local.
    private enum class SettingType { TEXT, TOGGLE }

    private val portableSettings get() = mapOf(
        "theme_mode" to SettingType.TEXT,
        "font_style" to SettingType.TEXT,
        "default_viewer" to SettingType.TEXT,
        "sort_mode" to SettingType.TEXT,
        "library_sort" to SettingType.TEXT,
        "locale_tag" to SettingType.TEXT,
        "ocr_language" to SettingType.TEXT,
        "accent_theme" to SettingType.TEXT,
        "quick_tools" to SettingType.TEXT,
        "auto_enhance_scan" to SettingType.TOGGLE,
        "auto_copy_to_documents" to SettingType.TOGGLE,
        "make_searchable" to SettingType.TOGGLE,
        "gallery_auto_crop" to SettingType.TOGGLE
    )

    /**
     * T1 (owner-approved 2026-11-20): the exact keys a Full Backup carries, so a test can prove
     * the device-local "Recent tools" habit (Prefs.KEY_RECENT_TOOLS) is not one of them.
     */
    internal fun portableSettingKeys(): Set<String> = portableSettings.keys

    private fun settings(): String = JSONObject().apply {
        val values = prefs.all
        portableSettings.forEach { (key, type) ->
            val value = values[key]
            when (type) {
                SettingType.TEXT -> if (value is String) put(key, value) else Unit
                SettingType.TOGGLE -> if (value is Boolean) put(key, value) else Unit
            }
        }
    }.toString()

    /**
     * How many document/entry folders a tree holds. The full-backup report counts these (a
     * document, a Vault entry), never the raw page files.
     */
    private fun countEntries(root: File): Int =
        root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.size ?: 0

    /** Files under [root] that the backup would copy (the same filter [copyTree] uses). */
    private fun countFiles(root: File): Int {
        if (!root.isDirectory) return 0
        return root.walkTopDown()
            .onEnter { !it.name.startsWith(".") }
            .count { it.isFile && !it.name.startsWith(".") }
    }

    /** Vault entry folders (a directory carrying an encrypted manifest), not raw file count. */
    private fun countVaultEntries(): Int =
        vaultDir.listFiles { f -> f.isDirectory && !f.name.startsWith(".") && File(f, "manifest.enc").isFile }
            ?.size ?: 0

    private fun copyTree(out: DataOutputStream, root: File, prefix: String) {
        if (!root.isDirectory) return
        val files = root.walkTopDown()
            .onEnter { it.name != ".git" }
            .filter { it.isFile }
            .filterNot { it.name.startsWith(".") }
            .sortedBy { it.path }
        for (file in files) {
            val relative = file.relativeTo(root).invariantSeparatorsPath
            writeFileEntry(out, "$prefix/$relative", file)
        }
    }

    private fun copyVault(out: DataOutputStream) {
        if (!vaultDir.isDirectory) return
        val files = vaultDir.walkTopDown()
            .onEnter { !it.name.startsWith(".") }
            .filter { it.isFile }
            // Root transaction markers and unknown controls are never portable. onEnter only
            // filters directories, so it cannot exclude a root .adding-* FILE by itself.
            .filter { it.parentFile != vaultDir || VaultControlBlobs.rootLimit(it.name) != null }
            // The fingerprint wrap is bound to this phone's Keystore; restoring it would be dead
            // weight and could shadow a working wrap.
            .filterNot { it.name == "keystore.bin" }
            .sortedBy { it.path }
        for (file in files) {
            val relative = file.relativeTo(vaultDir).invariantSeparatorsPath
            writeFileEntry(out, "vault2/$relative", file)
        }
    }

    private fun writeEntry(out: DataOutputStream, path: String, bytes: ByteArray) {
        out.writeByte(ENTRY)
        out.writeUTF(path)
        out.writeLong(bytes.size.toLong())
        out.write(bytes)
    }

    @androidx.annotation.VisibleForTesting
    internal fun writeFileEntryForTest(out: DataOutputStream, path: String, file: File) =
        writeFileEntry(out, path, file)

    /** Streams one file in 64 KiB pieces: a 5 MB page never sits in memory. */
    private fun writeFileEntry(out: DataOutputStream, path: String, file: File, expectedHash: String? = null) {
        archiveStreamProbe?.invoke(path)
        val digest = expectedHash?.let { java.security.MessageDigest.getInstance("SHA-256") }
        out.writeByte(ENTRY)
        out.writeUTF(path)
        // F4 (found by the MiniMax calibration): the length is declared before the bytes, so
        // exactly that many bytes must follow. A file that grows or shrinks while the backup runs
        // (OCR text saved in the background, a page edit) used to corrupt the archive's framing
        // silently: the backup looked fine and could not be restored. Now it fails honestly.
        val declared = file.length()
        out.writeLong(declared)
        FileInputStream(file).use { input ->
            val buffer = ByteArray(BUFFER)
            var left = declared
            while (left > 0) {
                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                if (read < 0) throw java.io.IOException("A file changed while the backup was being written: $path")
                out.write(buffer, 0, read)
                digest?.update(buffer, 0, read)
                left -= read
            }
            if (input.read() >= 0) {
                throw java.io.IOException("A file changed while the backup was being written: $path")
            }
        }
        if (digest != null && digest.digest().joinToString("") { "%02x".format(it) } != expectedHash)
            throw IOException("Digital member changed during backup")
    }


    /** Returns the number of oversized text entries that were skipped, for an honest report. */
    private fun replay(archive: File, staging: File): Int {
        val budget = BackupRestoreBudget(context, context.cacheDir, restoreLimits)
        var skippedText = 0
        DataInputStream(BufferedInputStream(FileInputStream(archive), BUFFER)).use { input ->
            var entries = 0
            while (true) {
                restoreLimits.checkCancelled()
                when (val tag = input.readUnsignedByte()) {
                    END -> {
                        if (input.read() != -1) throw VaultAuthException("Trailing backup archive data")
                        return skippedText
                    }
                    ENTRY -> {
                        if (++entries > restoreLimits.maxEntries) throw BackupResourceException(context)
                        val path = input.readUTF()
                        val size = input.readLong()
                        if (size < 0) throw VaultAuthException("Damaged backup entry")
                        if (size > MAX_ENTRY_BYTES) throw BackupResourceException(context)
                        val segments = path.split('/')
                        if (path.length > 1024 || segments.size > restoreLimits.maxDepth ||
                            segments.any { it.isEmpty() || it == "." }) {
                            throw BackupResourceException(context)
                        }
                        if (segments.first() == DigitalStorage.LIVE &&
                            (segments.size != 3 || !DigitalStorage.safeId(segments[1]) ||
                                segments[2] !in DigitalStorage.members + DigitalStorage.optionalMembers))
                            throw VaultAuthException("Invalid digital backup member")
                        // SECURITY_JUDGE 1.3.0 finding 4: format-specific caps for text
                        // that consumers read into memory. Skip oversized entries rather
                        // than publishing a file that could exhaust the heap later; the
                        // payload is still consumed so the next entry stays in sync.
                        val textCap = when {
                            path.endsWith("/ocr.txt") -> OcrStore.MAX_TEXT_BYTES
                            path.endsWith("/ocr_geo.txt") -> OcrStore.MAX_GEO_BYTES
                            path.endsWith("/draft.txt") -> DraftStore.MAX_MANIFEST_BYTES
                            else -> null
                        }
                        if (textCap != null && size > textCap) {
                            budget.requireFits(size)
                            skipExact(input, size)
                            skippedText++
                        } else {
                            // Validate lengths BEFORE making a file or allocating key/JSON/text arrays.
                            val cap = when {
                                path == VAULT_KEY_ENTRY -> 32L
                                segments.size == 2 && segments[0] == "vault2" ->
                                    VaultControlBlobs.rootLimit(segments[1]) ?: MAX_ENTRY_BYTES
                                path == "settings.json" || path == "manifest.json" -> MAX_SETTINGS_BYTES
                                path.endsWith("/meta.txt") -> MAX_META_BYTES
                                segments.first() == DigitalStorage.LIVE -> when {
                                    segments.size != 3 || !DigitalStorage.safeId(segments[1]) ||
                                        segments[2] !in DigitalStorage.members + DigitalStorage.optionalMembers ->
                                        throw VaultAuthException("Invalid digital backup member")
                                    segments[2] == DigitalStorage.PAGES -> DigitalStorage.MAX_MANIFEST_BYTES
                                    segments[2] == DigitalStorage.PDF -> DigitalStorage.MAX_PDF_BYTES
                                    segments[2] == DigitalStorage.LOCK -> 4096L
                                    else -> DigitalStorage.MAX_META_BYTES
                                }
                                else -> MAX_ENTRY_BYTES
                            }
                            if (size > cap || (path == VAULT_KEY_ENTRY && size != 32L)) {
                                throw BackupResourceException(context)
                            }
                            budget.requireFits(size)
                            val target = safeTarget(staging, path)
                            // Check the private filesystem rather than retaining all attacker-supplied
                            // names in a potentially very large in-memory duplicate set.
                            if (target.exists()) throw VaultAuthException("Duplicate backup entry")
                            target.parentFile?.mkdirs()
                            BufferedOutputStream(FileOutputStream(target), BUFFER).use { out ->
                                copyExact(input, budget.output(out), size)
                            }
                        }
                    }
                    else -> throw VaultAuthException("Damaged backup (tag $tag)")
                }
            }
        }
    }

    /** Rejects absolute paths, `..` and anything that would land outside [root]. */
    private fun safeTarget(root: File, path: String): File {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\') || path.contains("..")) {
            throw VaultAuthException("Damaged backup entry name")
        }
        val target = File(root, path)
        val rootPath = root.canonicalPath + File.separator
        if (!target.canonicalPath.startsWith(rootPath)) throw VaultAuthException("Damaged backup entry name")
        return target
    }

    private fun copyExact(input: DataInputStream, out: java.io.OutputStream, size: Long) {
        val buffer = ByteArray(BUFFER)
        var remaining = size
        while (remaining > 0) {
            val wanted = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, wanted)
            if (read < 0) throw VaultAuthException("The backup file is incomplete")
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    /** Consumes an entry's bytes without writing them (skipped oversized text). */
    private fun skipExact(input: DataInputStream, size: Long) {
        val buffer = ByteArray(BUFFER)
        var remaining = size
        while (remaining > 0) {
            val wanted = minOf(remaining, buffer.size.toLong()).toInt()
            val read = input.read(buffer, 0, wanted)
            if (read < 0) throw VaultAuthException("The backup file is incomplete")
            remaining -= read
        }
    }

    private fun applyStaging(staging: File, oldVaultKey: ByteArray?, c: ApplyCounters): Report {
        // 1. Documents.
        docsDir.mkdirs()
        val existingNames = repo.iterateLiveDocs()
            .mapNotNull { d -> File(d, "meta.txt").takeIf { it.isFile }?.let { nameOf(it) } }
            .toMutableSet()
        val restored = staging.resolve("documents")
        restored.listFiles { f -> f.isDirectory }?.sortedBy { it.name }?.forEach { dir ->
            // B1: check between documents so a large restore stays cancellable, and so a
            // refusal here yields a partial report (see restoreWhileActive) instead of an
            // exception that would claim nothing changed after documents already landed.
            restoreLimits.checkCancelled()
            val id = dir.name
            if (!isSafeId(id)) {
                c.docsFailed++
                c.warnings.add(context.getString(R.string.b1_restore_doc_failed))
                return@forEach
            }
            if (File(docsDir, id).exists() || digital.hasLive(id)) { c.docsAlreadyHere++; return@forEach }
            if (digital.reserves(id)) { c.docsFailed++; return@forEach }
            // A digital metadata marker must never be adopted into the old namespace.
            val kind = runCatching {
                File(dir, "meta.txt").takeIf { it.isFile }?.let { readBoundedText(it, MAX_META_BYTES) }
                    ?.lineSequence()?.drop(3)?.any { it.startsWith("content_kind=") && it != "content_kind=raster" }
            }.getOrDefault(true)
            if (kind == true || File(dir, DigitalStorage.PAGES).exists()) { c.docsFailed++; return@forEach }
            val name = File(dir, "meta.txt").takeIf { it.isFile }?.let { nameOf(it) } ?: id
            var targetId = id
            if (name in existingNames) {
                targetId = freeId()
                val meta = File(dir, "meta.txt")
                if (meta.isFile) {
                    val lines = readBoundedText(meta, MAX_META_BYTES).reader().readLines().toMutableList()
                    if (lines.isNotEmpty()) lines[0] = "$name (restored)"
                    Durable.atomicWriteText(meta, lines.joinToString("\n") + "\n")
                }
            }
            val target = File(docsDir, targetId)
            val placed = repo.withImportDiscardLock {
                if (target.exists() || digital.reserves(targetId)) return@withImportDiscardLock false
                // A digital import might have claimed the title after the restore snapshot.
                val currentName = File(dir, "meta.txt").takeIf { it.isFile }?.let { nameOf(it) }
                if (currentName != null && repo.listDocuments(includeVaulted = true).any { it.name == currentName }) {
                    repo.resolveNameBeforePublish(dir)
                }
                OpFaults.at("fullbackup:raster_before_publish")
                val renamed = try {
                    dir.renameTo(target)
            } catch (_: SecurityException) {
                false
            }
                renamed || try {
                // B1: a rename can fail across storage volumes or on a locked source. Copy the
                // whole document into a hidden staging folder first, then publish by rename;
                // a crash never leaves half a document visible in the Library.
                val stage = File(docsDir, ".restore-$targetId-${UUID.randomUUID().toString().take(8)}")
                try {
                    dir.copyRecursively(stage, overwrite = false)
                    if (!stage.renameTo(target)) throw IOException("Could not publish the restored document")
                    dir.deleteRecursively()
                    true
                } catch (_: Exception) {
                    stage.deleteRecursively()
                    target.deleteRecursively()
                    false
                }
            } catch (_: Exception) {
                false
            }
            }
            if (placed) {
                c.documents++
                existingNames.add(if (targetId == id) name else "$name (restored)")
            } else {
                c.docsFailed++
            }
        }

        // Digital authorities remain isolated even on restore with import disabled.
        staging.resolve(DigitalStorage.LIVE).listFiles().orEmpty().sortedBy { it.name }.forEach { input ->
            restoreLimits.checkCancelled()
            val id = input.name
            if (!DigitalStorage.safeId(id)) {
                c.docsFailed++
                c.warnings.add(context.getString(R.string.b1_restore_doc_failed))
                return@forEach
            }
            val exists = repo.withImportDiscardLock { repo.getDocument(id) != null }
            if (exists) {
                c.docsAlreadyHere++
                return@forEach
            }
            try {
                // W7b-7: a digital lock record and its encrypted canonical are restored as one
                // unit. A record beside a plaintext PDF (or a lock without a PDF) is a damaged
                // backup, so nothing is published.
                val lock = File(input, DigitalStorage.LOCK)
                if (lock.isFile) {
                    val pdf = File(input, DigitalStorage.PDF)
                    val record = com.scanwhirl.app.util.DigitalProtection.readLock(lock)
                    if (!DigitalStorage.owned(lock) || lock.length() !in 1..4096L ||
                        !pdf.isFile || PdfProtection.isEncrypted(pdf) != true ||
                        record == null || record.id != input.name ||
                        record.pdfSha256 != com.scanwhirl.app.util.Sha256.of(pdf)
                    ) {
                        throw IOException("Digital library lock does not match its PDF")
                    }
                }
                repo.digitalTransaction.restore(input.canonicalFile)
                c.documents++
            } catch (_: Exception) {
                c.docsFailed++
                c.warnings.add(context.getString(R.string.b1_restore_doc_failed))
            }
        }

        // 2. Vault: adopt the backup's identity into an empty Vault, or re-encrypt entry by entry
        //    into this phone's Vault with its own key.
        val restoredVault = staging.resolve("vault2")
        // Local transaction markers are never portable authority, even in a keyed archive.
        // Apply the root allowlist on every restore path, not just first-Vault adoption.
        val unknownRoots = restoredVault.listFiles().orEmpty().filter {
            it.name.startsWith(".") || (it.isFile && VaultControlBlobs.rootLimit(it.name) == null)
        }
        unknownRoots.forEach { it.deleteRecursively() }
        if (unknownRoots.isNotEmpty()) {
            c.warnings.add(context.getString(R.string.backup_vault_entries_rejected, unknownRoots.size))
        }
        if (restoredVault.isDirectory && oldVaultKey == null) {
            // S6A: password-only backups of a locked Vault cannot authenticate its contents.
            // Skip the ENTIRE Vault part, including wraps/settings, before touching vaultDir.
            c.warnings.add(context.getString(R.string.backup_vault_unverifiable_skipped))
        } else if (restoredVault.isDirectory) {
            val checkedVaultKey = checkNotNull(oldVaultKey)
            val targetSetUp = File(vaultDir, "recovery.bin").let { it.isFile && it.length() > 0 }
            // R03 NEW-1: keystore.bin never travels, so an adopted recovery.bin is this phone's
            // only lasting wrap. One that cannot even be parsed would mark the Vault "set up"
            // while no code could ever open it: check it structurally first (the same rules
            // VaultKeyWrap.open applies) and, if it fails, reject the whole Vault part before
            // touching vaultDir.
            val restoredWrap = restoredVault.resolve("recovery.bin")
            val wrapUnusable = !targetSetUp && restoredWrap.isFile && !runCatching {
                VaultKeyWrap.isWellFormed(VaultControlBlobs.read(restoredWrap, VaultControlBlobs.MAX_WRAP_BYTES))
            }.getOrDefault(false)
            if (wrapUnusable) {
                c.warnings.add(
                    context.getString(R.string.backup_vault_entries_rejected, restoredVault.listFiles().orEmpty().size)
                )
            } else if (!targetSetUp) {
                // A4: never adopt an entry unless its key is installed first. A missing or
                // structurally unusable recovery wrap means the whole Vault payload is skipped;
                // the archive remains intact for a later restore.
                val wrapBytes = if (restoredWrap.isFile && restoredWrap.length() > 0L) {
                    runCatching {
                        VaultControlBlobs.read(restoredWrap, VaultControlBlobs.MAX_WRAP_BYTES)
                    }.getOrNull()
                } else null
                if (wrapBytes == null || !runCatching { VaultKeyWrap.isWellFormed(wrapBytes!!) }.getOrDefault(false)) {
                    c.warnings.add(
                        context.getString(R.string.backup_vault_entries_rejected, restoredVault.listFiles().orEmpty().size)
                    )
                } else {
                    vaultDir.mkdirs()
                    // Leftovers of a setup that never published its "set up" blob belong to no
                    // Vault and must never shadow the backup's own wraps (review MUST-FIX 2).
                    listOf("passcode.bin", "keystore.bin").forEach { name ->
                        File(vaultDir, name).delete()
                        File(vaultDir, "$name.tmp").delete()
                    }
                    // THE COMMIT POINT: install the key before any entry. From here every entry
                    // that lands in vaultDir is readable immediately, even after a kill.
                    Durable.atomicWrite(File(vaultDir, "recovery.bin"), wrapBytes)
                    Durable.syncDir(vaultDir)
                    OpFaults.at("fullbackup:vault_key_installed")
                    var rejected = 0
                    restoredVault.listFiles()?.sortedBy { it.name }?.forEach { from ->
                        if (from.name == "recovery.bin") return@forEach
                        val to = File(vaultDir, from.name)
                        if (to.exists()) return@forEach
                        if (from.name.startsWith(".") ||
                            (from.isFile && VaultControlBlobs.rootLimit(from.name) == null) ||
                            (from.isDirectory && !isSafeId(from.name))
                        ) {
                            rejected++
                            return@forEach
                        }
                        if (from.isFile) {
                            val ok = runCatching {
                                VaultControlBlobs.read(from, checkNotNull(VaultControlBlobs.rootLimit(from.name)))
                                when (from.name) {
                                    "passcode.bin" -> VaultKeyWrap.isWellFormed(
                                        VaultControlBlobs.read(from, VaultControlBlobs.MAX_WRAP_BYTES)
                                    )
                                    VaultPasswords.FILE_NAME -> VaultPasswords.verifyFile(from, checkedVaultKey)
                                    else -> false
                                }
                            }.getOrDefault(false)
                            if (!ok) { rejected++; return@forEach }
                            val bytes = runCatching {
                                VaultControlBlobs.read(from, checkNotNull(VaultControlBlobs.rootLimit(from.name)))
                            }.getOrNull() ?: run { rejected++; return@forEach }
                            Durable.atomicWrite(to, bytes)
                            c.extras++
                            return@forEach
                        }
                        // S5B (red-team): an adopted entry is checked before it is published,
                        // exactly like a merged one: manifest, contained paths and every declared
                        // file authenticated against its size and digest. A damaged or crafted
                        // entry is skipped and reported, never counted as restored.
                        val ok = runCatching { vault.validateStagedEntryForAdoption(from, checkedVaultKey) }.isSuccess
                        if (!ok) {
                            rejected++
                            return@forEach
                        }
                        // The per-entry receipt proves ownership if the key disappears before the
                        // rename. It is removed as soon as the entry is published.
                        val receipt = File(vaultDir, ".adopting-${from.name}")
                        Durable.atomicWriteText(receipt, "v1\n${from.name}\n")
                        Durable.syncDir(vaultDir)
                        if (from.renameTo(to)) {
                            c.vaultEntries++
                            receipt.delete()
                            OpFaults.at("fullbackup:vault_entry_moved")
                        } else {
                            receipt.delete()
                            rejected++
                        }
                    }
                    if (rejected > 0) {
                        c.warnings.add(context.getString(R.string.backup_vault_entries_rejected, rejected))
                    }
                    // The send-side all-IDs receipt is never deletion authority.
                    File(vaultDir, ".adopting").delete()
                    Durable.syncDir(vaultDir)
                    // The restore typed the backup's recovery code, so the adopted Vault is known:
                    // a pending marker left by an interrupted setup is not owed any more.
                    runCatching { vault.markConfirmationPassed() }
                }
            } else if (vault.isConfirmationPending()) {
                // Review VAULT-F1: setup() unlocks a Vault whose recovery code has not passed its
                // four-character check, so a full restore used to publish verified entries into a
                // Vault that is not finished. Nothing is published; the library part is restored
                // and the report says the Vault part waits for the same code check as everything
                // else. The archive is not touched, so restoring it again afterwards merges.
                c.warnings.add(context.getString(R.string.vault_pending_restore_deferred))
            } else if (!vault.isUnlocked()) {
                c.vaultLocked = true
            } else {
                restoredVault.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
                    ?.sortedBy { it.name }
                    ?.forEach { dir ->
                        runCatching { vault.restoreEntryFromBackup(dir, checkedVaultKey) }
                            .onSuccess { result ->
                                if (result.skipped) c.vaultAlreadyHere++ else c.vaultReencrypted++
                            }
                            .onFailure {
                                // F-05: log the category only; the person reads a stable sentence.
                                Log.w(TAG, "vault entry restore failed")
                                c.warnings.add(context.getString(R.string.backup_restore_vault_entry_failed))
                            }
                    }
            }
        }

        // 2b. Legacy Vault flags (B1/A6). `vault_pin_sha256` is device state and deliberately
        // never travels with a backup, so a restored `vault.flag` would hide its document from
        // every screen with no PIN that could open it: unreachable, not restored. This runs
        // AFTER Vault adoption because an archive that carries a Vault may make this phone a
        // Vault phone during this same restore; clearing the flag first would expose the
        // documents before their key is installed.
        val legacyFlagged = legacyVaultFlagged()
        if (legacyFlagged.isNotEmpty() && !vault.hasLegacyPin()) {
            val archiveHasVault = restoredVault.isDirectory &&
                File(restoredVault, "recovery.bin").let { it.isFile && it.length() > 0L }
            when {
                !vault.isSetUp() && !archiveHasVault -> {
                    c.warnings.add(quantity(R.plurals.backup_legacy_vault_visible, legacyFlagged.size))
                    clearLegacyVaultFlags()
                }
                !vault.isSetUp() -> {
                    // The archive's Vault could not be adopted: keep them hidden, never expose
                    // content that a later restore can still open.
                    c.warnings.add(quantity(R.plurals.backup_legacy_vault_pending, legacyFlagged.size))
                }
                vault.isUnlocked() -> {
                    runCatching { vault.migrateLegacyVault() }
                    val remaining = legacyVaultFlagged()
                    if (remaining.isNotEmpty()) {
                        // A migration failure keeps them hidden; the next unlock retries it.
                        c.warnings.add(quantity(R.plurals.backup_legacy_vault_pending, remaining.size))
                    }
                }
                else -> c.warnings.add(quantity(R.plurals.backup_legacy_vault_pending, legacyFlagged.size))
            }
        }

        // 3. Signatures, stamps, drafts: add what is missing.
        listOf("signatures" to sigDir, "stamps" to stampDir, "drafts" to draftDir).forEach { (name, target) ->
            val from = staging.resolve(name)
            if (!from.isDirectory) return@forEach
            target.mkdirs()
            from.walkTopDown().filter { it.isFile }.forEach { file ->
                val relative = file.relativeTo(from).invariantSeparatorsPath
                val to = File(target, relative)
                if (to.exists()) return@forEach
                to.parentFile?.mkdirs()
                if (file.renameTo(to)) c.extras++
            }
        }

        // 4. Settings: only known portable preferences, and never replace a choice on this phone.
        val settingsFile = staging.resolve("settings.json")
        if (settingsFile.isFile) {
            runCatching {
                val json = JSONObject(readBoundedText(settingsFile, MAX_SETTINGS_BYTES))
                val edit = prefs.edit()
                portableSettings.forEach { (key, type) ->
                    if (prefs.contains(key)) return@forEach
                    val value = json.opt(key)
                    when (type) {
                        SettingType.TEXT -> if (value is String) edit.putString(key, value) else Unit
                        SettingType.TOGGLE -> if (value is Boolean) edit.putBoolean(key, value) else Unit
                    }
                }
                edit.apply()
            }.onFailure {
                Log.w(TAG, "settings restore failed")
                c.warnings.add(context.getString(R.string.backup_restore_settings_failed))
            }
        }

        return c.toReport()
    }

    private fun nameOf(meta: File): String = try {
        readBoundedText(meta, MAX_META_BYTES).lineSequence().firstOrNull()?.takeIf { it.isNotBlank() }
            ?: meta.parentFile?.name.orEmpty()
    } catch (_: IOException) {
        meta.parentFile?.name.orEmpty()
    }

    /** Also bound the reads themselves, even if a local file changes after replay validation. */
    private fun readBoundedText(file: File, cap: Long): String {
        if (file.length() > cap) throw BackupResourceException(context)
        val bytes = java.io.ByteArrayOutputStream()
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), cap - total + 1).toInt())
                if (count < 0) break
                if (count.toLong() > cap - total) throw BackupResourceException(context)
                bytes.write(buffer, 0, count)
                total += count
            }
        }
        return bytes.toString(Charsets.UTF_8.name())
    }

    private fun freeId(): String {
        while (true) {
            val id = UUID.randomUUID().toString().take(8)
            if (!File(docsDir, id).exists() && !File(vaultDir, id).exists() && !digital.reserves(id)) return id
        }
    }

    private fun isSafeId(id: String): Boolean =
        id.isNotEmpty() && id.length <= 64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    /** Documents still flagged as legacy Vault items in the library. */
    private fun legacyVaultFlagged(): List<File> =
        docsDir.listFiles { f -> f.isDirectory && File(f, VAULT_FLAG).isFile }.orEmpty().toList()

    /** One warning sentence with its count (Arabic digits, English/Hindi plural rules). */
    private fun quantity(id: Int, count: Int): String =
        context.resources.getQuantityString(id, count, count)

    /**
     * Drops the legacy flag from documents nothing can open any more. The content stays in the
     * library; only the "hide me" marker goes, so the document is reachable again.
     */
    private fun clearLegacyVaultFlags() {
        legacyVaultFlagged().forEach { File(it, VAULT_FLAG).delete() }
    }

    companion object {
        const val MIN_PASSWORD = 10
        private const val TAG = "FullBackup"
        const val PREF_LAST_BACKUP = "full_backup_last_at"
        const val PREF_REMIND = "full_backup_remind"
        /** The non-secret "Vault setup not checked yet" marker (Prefs); device state only. */
        private const val PREF_VAULT_PENDING = "vault_setup_confirm_pending"
        const val EXTENSION = "swbackup"
        const val MIME = "application/octet-stream"
        /**
         * A single picked backup is limited to 2 GiB (larger than the PDF import cap).
         * Restore needs the encrypted ingress, authenticated plaintext and staged files at once;
         * an unbounded archive is not safe on a budget phone. This does not change crypto framing.
         */
        const val MAX_ARCHIVE_BYTES = 2L * 1024 * 1024 * 1024
        internal const val MAX_SETTINGS_BYTES = 1024L * 1024
        internal const val MAX_META_BYTES = 64L * 1024

        private val MAGIC = "SWFULLB1".toByteArray(Charsets.UTF_8)
        private const val VERSION = 3
        private const val MIN_VERSION = 1
        private const val ENTRY = 1
        internal const val VAULT_KEY_ENTRY = "vault-key.bin"
        private const val VAULT_FLAG = "vault.flag"

        /**
         * How many backup writes/restores this process is running. The cold-start privacy sweep
         * never deletes the cache files of a running job (`fullbackup-<id>.tmp`,
         * `restore-<id>.tmp`, `restore-<id>/`), so a sweep fired while one is active cannot
         * break it.
         */
        private val activeJobs = java.util.concurrent.atomic.AtomicInteger(0)

        internal val isRunning: Boolean get() = activeJobs.get() > 0

        private fun <T> withActiveJob(block: () -> T): T {
            activeJobs.incrementAndGet()
            try {
                return block()
            } finally {
                activeJobs.decrementAndGet()
            }
        }
        private const val END = 0
        private const val BUFFER = 64 * 1024
        private const val MAX_ENTRY_BYTES = 512L * 1024 * 1024

        /** SEC1 1.3.0: test seam for the derived export-key wipe; null in production. */
        @androidx.annotation.VisibleForTesting
        internal var exportKeyWipeProbe: (() -> Unit)? = null
        @Volatile internal var archiveStreamProbe: ((String) -> Unit)? = null
    }
}

/** Running accounting for scratch output, including before each decrypted chunk reaches disk. */
internal class BackupRestoreBudget(
    private val context: Context?,
    private val root: File,
    private val limits: FullBackup.RestoreLimits
) {
    private var written = 0L

    fun requireFits(bytes: Long) {
        limits.checkCancelled()
        if (bytes < 0 || bytes > limits.maxBytes - written) {
            throw BackupResourceException(context)
        }
        if (limits.space(root) < HEADROOM + minOf(bytes, 64L * 1024)) {
            throw BackupResourceException(context, noSpace = true)
        }
    }

    fun output(out: java.io.OutputStream): java.io.OutputStream = object : java.io.OutputStream() {
        override fun write(value: Int) {
            requireFits(1)
            out.write(value)
            written++
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            requireFits(length.toLong())
            out.write(bytes, offset, length)
            written += length
        }
        override fun flush() = out.flush()
    }

    companion object {
        // Beyond ingress's shared 16 MiB reserve, leave 64 MiB during scratch expansion.
        const val HEADROOM = 64L * 1024 * 1024
    }
}

class BackupResourceException(context: Context?, val noSpace: Boolean = false) : IOException(
    context?.getString(if (noSpace) R.string.s6c_backup_no_space else R.string.s6c_backup_limits)
)
