package com.scanwhirl.app.store.vault

import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.store.backup.BackupRestoreBudget
import com.scanwhirl.app.store.backup.FullBackup
import com.scanwhirl.app.store.backup.BackupResourceException
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

/**
 * The `.swvault` backup container: the Vault key wrapped by the recovery code plus every
 * already-encrypted file of every entry, plus the small Vault-owned files (the remembered PDF
 * passwords). It can be saved anywhere (Drive, a PC) because the contents are unreadable without
 * the recovery code, and it restores on a new phone with the code alone.
 *
 * Layout (streamed, never the whole backup in memory):
 *   "SWVAULT1" | int version | int recoveryLen | recovery blob
 *   | int entryCount | { UTF id | int fileCount | { UTF name | long len | bytes } }
 *   | int extraCount | { UTF name | long len | bytes }          (version 2 and later)
 *   | int digitalCount | { UTF id }                             (version 3 and later)
 *
 * Version 1 files (written before remembered passwords existed) still restore. Version 3 is
 * written only when a digital entry is present; an older reader rejects an unknown version
 * before it touches any file, so a downgrade can never adopt or destroy a digital entry.
 */
object VaultBackup {

    const val EXTENSION = "swvault"
    const val MIME = "application/octet-stream"

    /** The container version that carries the digital entry list. */
    const val VERSION_WITH_DIGITAL = 3

    private val MAGIC = "SWVAULT1".toByteArray(Charsets.UTF_8)
    private const val VERSION = VERSION_WITH_DIGITAL
    private const val MIN_VERSION = 1
    private const val MAX_ENTRIES = 10_000
    private const val MAX_FILES = VaultStore.MAX_ENTRY_RECORDS + 1
    private const val MAX_EXTRAS = 32
    private const val MAX_RECOVERY_BLOB = 4_096
    private const val COPY_BUFFER = 64 * 1024

    data class Contents(
        val recoveryBlob: ByteArray,
        val entryIds: List<String>,
        /** Unencrypted-by-the-container files such as `passwords.bin`, extracted into the staging root. */
        val extras: List<File> = emptyList(),
        /** Container version 1, 2 or 3. */
        val version: Int = 2,
        /** Entry ids declared digital by version 3. */
        val digitalIds: List<String> = emptyList()
    )

    /**
     * Writes [entryDirs] (each `vault2/<id>` directory) and [extraFiles] (already encrypted with
     * the vault key) into [dest], atomically. [digitalIds] must name the entries whose manifest is
     * the digital version; only then is the version 3 header written.
     */
    fun write(
        dest: File,
        recoveryBlob: ByteArray,
        entryDirs: List<File>,
        extraFiles: List<File> = emptyList(),
        digitalIds: List<String> = emptyList(),
        /** Authenticates each extracted entry with the live key before the archive is published. */
        verifyEntry: ((File) -> Unit)? = null
    ) {
        if (recoveryBlob.isEmpty() || recoveryBlob.size > MAX_RECOVERY_BLOB) {
            throw IOException("The Vault key file is not usable for a backup")
        }
        // S4: a backup never replaces or truncates a file that already has content.
        if (dest.exists() && dest.length() > 0) throw IOException("The backup file already exists")
        val version = if (digitalIds.isEmpty()) 2 else VERSION_WITH_DIGITAL
        val part = File(dest.parentFile, "${dest.name}.part")
        try {
            dest.parentFile?.mkdirs()
            FileOutputStream(part).use { fos ->
                val out = DataOutputStream(BufferedOutputStream(fos))
                out.write(MAGIC)
                out.writeInt(version)
                out.writeInt(recoveryBlob.size)
                out.write(recoveryBlob)

                val dirs = entryDirs.filter { it.isDirectory }
                out.writeInt(dirs.size)
                dirs.forEach { dir ->
                    val files = dir.listFiles()
                        ?.filter { it.isFile && !it.name.startsWith(".") }
                        ?.sortedBy { it.name }
                        .orEmpty()
                    out.writeUTF(dir.name)
                    out.writeInt(files.size)
                    files.forEach { file ->
                        out.writeUTF(file.name)
                        writeFilePayload(out, file)
                    }
                }

                val extras = extraFiles.filter { it.isFile }
                out.writeInt(extras.size)
                extras.forEach { file ->
                    out.writeUTF(file.name)
                    writeFilePayload(out, file)
                }
                if (version == VERSION_WITH_DIGITAL) {
                    out.writeInt(digitalIds.size)
                    digitalIds.forEach { out.writeUTF(it) }
                }
                out.flush()
                Durable.syncStream(fos, part)
            }
            // S4/V: read the staged archive back before it gets the final name. Framing,
            // version, recovery blob and every declared member must parse again.
            val check = File(dest.parentFile, "${dest.name}.check-${UUID.randomUUID().toString().take(8)}")
            try {
                val contents = extract(part, check)
                if (contents.entryIds.size != entryDirs.count { it.isDirectory }) {
                    throw IOException("The backup could not be verified")
                }
                if (verifyEntry != null) {
                    contents.entryIds.forEach { id -> verifyEntry(File(check, id)) }
                }
            } finally {
                check.deleteRecursively()
            }
            // S4: recheck immediately before publishing; a destination that gained content
            // while this archive was written is never overwritten.
            if (dest.exists() && dest.length() > 0) throw IOException("The backup file already exists")
            if (!part.renameTo(dest)) throw IOException("Could not write the backup file")
        } catch (e: Exception) {
            part.delete()
            throw e
        }
    }

    /**
     * Extracts a backup into [into] (a private staging directory), never trusting names.
     * The caller verifies every entry with the unwrapped key before publishing it.
     */
    fun extract(src: File, into: File, limits: FullBackup.RestoreLimits = FullBackup.RestoreLimits()): Contents {
        if (!into.mkdirs()) throw IOException("Could not prepare the restore folder")
        try {
            return extractStaged(src, into.canonicalFile, limits)
        } catch (failure: Throwable) {
            into.deleteRecursively()
            throw failure
        }
    }

    private fun extractStaged(src: File, root: File, limits: FullBackup.RestoreLimits): Contents {
        val budget = BackupRestoreBudget(null, root, limits)
        DataInputStream(BufferedInputStream(FileInputStream(src))).use { input ->
            limits.checkCancelled()
            var files = 0
            val magic = ByteArray(MAGIC.size).also { input.readFully(it) }
            if (!magic.contentEquals(MAGIC)) throw VaultAuthException("Not a ScanWhirl Vault backup")
            val version = input.readInt()
            if (version !in MIN_VERSION..VERSION) throw VaultAuthException("Unsupported Vault backup")
            val recoveryLength = input.readInt()
            if (recoveryLength <= 0 || recoveryLength > MAX_RECOVERY_BLOB) {
                throw VaultAuthException("Damaged Vault backup")
            }
            val recoveryBlob = ByteArray(recoveryLength).also { input.readFully(it) }

            val entryCount = input.readInt()
            if (entryCount !in 0..MAX_ENTRIES) throw VaultAuthException("Damaged Vault backup")
            val ids = ArrayList<String>(entryCount)
            val seenIds = HashSet<String>()
            repeat(entryCount) {
                val id = input.readUTF()
                if (!VaultStore.isSafeEntryId(id) || !seenIds.add(id)) throw VaultAuthException("Damaged Vault backup")
                val dir = VaultStore.containedFile(root, id)
                if (!dir.mkdir()) throw IOException("Could not prepare the restore folder")
                val fileCount = input.readInt()
                if (fileCount !in 0..MAX_FILES) throw VaultAuthException("Damaged Vault backup")
                val names = HashSet<String>()
                repeat(fileCount) {
                    limits.checkCancelled()
                    if (++files > limits.maxEntries) throw BackupResourceException(null)
                    val name = input.readUTF()
                    if ((name != "manifest.enc" && !VaultStore.isSafeStoredName(name)) || !names.add(name.lowercase())) {
                        throw VaultAuthException("Damaged Vault backup")
                    }
                    val length = input.readLong()
                    val maxPlainLength =
                        if (name == "manifest.enc") VaultStore.MAX_MANIFEST_BYTES else VaultStore.MAX_RECORD_BYTES
                    if (length !in 1..VaultCrypto.encryptedLength(maxPlainLength)) throw VaultAuthException("Damaged Vault backup")
                    budget.requireFits(length)
                    val dest = VaultStore.containedFile(dir, name)
                    FileOutputStream(dest).use { out -> copy(input, budget.output(out), length) }
                }
                ids += id
            }

            val extras = ArrayList<File>()
            if (version >= 2) {
                val extraCount = input.readInt()
                if (extraCount !in 0..MAX_EXTRAS) throw VaultAuthException("Damaged Vault backup")
                repeat(extraCount) {
                    limits.checkCancelled()
                    if (++files > limits.maxEntries) throw BackupResourceException(null)
                    val name = input.readUTF()
                    // The only extra ever written by VaultStore is the encrypted password list.
                    if (name != VaultPasswords.FILE_NAME || extras.isNotEmpty()) throw VaultAuthException("Damaged Vault backup")
                    val length = input.readLong()
                    if (length !in 1..VaultCrypto.encryptedLength(VaultStore.MAX_MANIFEST_BYTES)) {
                        throw VaultAuthException("Damaged Vault backup")
                    }
                    budget.requireFits(length)
                    val dest = VaultStore.containedFile(root, name)
                    FileOutputStream(dest).use { out -> copy(input, budget.output(out), length) }
                    extras += dest
                }
            }
            val digitalIds = ArrayList<String>()
            if (version >= VERSION_WITH_DIGITAL) {
                val count = input.readInt()
                if (count !in 0..MAX_ENTRIES) throw VaultAuthException("Damaged Vault backup")
                val seen = HashSet<String>()
                repeat(count) {
                    val id = input.readUTF()
                    if (!VaultStore.isSafeEntryId(id) || !seen.add(id) || id !in ids) {
                        throw VaultAuthException("Damaged Vault backup")
                    }
                    digitalIds += id
                }
            }
            // Version 1 deliberately stops after the entries and has no extras to publish.
            if (version >= 2 && input.read() != -1) throw VaultAuthException("Damaged Vault backup")
            return Contents(recoveryBlob, ids, extras, version, digitalIds)
        }
    }

    /**
     * The declared byte count and emitted bytes must match. A Vault file can change after
     * its length is read (for example, a password list being updated). Writing its second
     * length into the stream silently corrupts all following entries, so sample it once,
     * stream exactly that many bytes and refuse a trailing byte or early EOF.
     * The caller discards the .part file on every failure, preserving an older backup.
     */
    private fun writeFilePayload(out: DataOutputStream, file: File) {
        val declared = file.length()
        out.writeLong(declared)
        FileInputStream(file).use { input ->
            copy(input, out, declared)
            if (input.read() >= 0) {
                throw IOException("A Vault file changed while the backup was being written")
            }
        }
    }

    private fun copy(input: java.io.InputStream, out: java.io.OutputStream, length: Long) {
        val buffer = ByteArray(COPY_BUFFER)
        var remaining = length
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(remaining, COPY_BUFFER.toLong()).toInt())
            if (n < 0) throw VaultAuthException("The Vault backup is incomplete")
            out.write(buffer, 0, n)
            remaining -= n
        }
    }

}
