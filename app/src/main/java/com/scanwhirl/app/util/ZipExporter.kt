package com.scanwhirl.app.util

import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.SafePublish
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Packs several saved scans or result files into one ZIP.
 *
 * The archive is a group output: every requested entry must be present, or the export fails and
 * publishes nothing. The old writer opened the final name directly and silently skipped a missing
 * or empty member, so a success could hold only part of the requested set (release audit #9/#12).
 *
 * The bytes are staged in a private sibling temp, every entry is counted and re-opened from the
 * staged ZIP, then fsynced and renamed. [isCancelled] is asked immediately before that rename.
 */
object ZipExporter {

    fun export(
        docs: List<ScanDocument>,
        outFile: File,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted }
    ) {
        require(docs.isNotEmpty()) { "No scans to export" }
        exportFiles(ShareUtils.documentItems(docs), outFile, isCancelled)
    }

    /**
     * Writes [entries] (file to display name) into [outFile]. Every requested file must exist and
     * be non-empty: a partial archive is a failure, not a smaller success. Names that collide
     * (ignoring case) are numbered before the extension. H2-1: callers pass the document's own
     * name, never the stored `scan.pdf` name.
     */
    fun exportFiles(
        entries: List<Pair<File, String>>,
        outFile: File,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted }
    ) {
        if (entries.isEmpty()) throw IllegalArgumentException("ZIP export produced no entries")
        val missing = entries.count { !it.first.isFile || it.first.length() <= 0L }
        // NEW-1 / B4: a closed empty ZipOutputStream still writes a 22-byte END record, so a
        // length check cannot detect "nothing exported". Keep the old zero-entry message.
        if (missing == entries.size) throw IllegalArgumentException("ZIP export produced no entries")
        if (missing > 0) {
            throw SafePublish.Failure.Verify(
                "ZIP export is incomplete: $missing requested " +
                    (if (missing == 1) "item is" else "items are") + " missing"
            )
        }
        SafePublish.publishFileBlocking(
            destination = outFile,
            minBytes = 22L,
            replace = true,
            isCancelled = isCancelled,
            verify = { staged -> verifyArchive(staged, entries.size) }
        ) { staged ->
            val names = ExportNames.Allocator()
            ZipOutputStream(staged.outputStream()).use { zip ->
                for ((file, displayName) in entries) {
                    val name = names.file(ExportNames.sanitizeFileName(displayName))
                    zip.putNextEntry(ZipEntry(name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    /**
     * Re-opens the staged archive. This is the independent check that a successful ZIP envelope
     * actually holds every entry the writer said it wrote (a truncated or lying writer cannot pass).
     */
    private fun verifyArchive(staged: File, expectedEntries: Int) {
        require(staged.isFile && staged.length() > 0L) { "The ZIP is empty" }
        ZipFile(staged).use { zip ->
            val seen = zip.entries().toList()
            require(seen.size == expectedEntries) {
                "The ZIP has ${seen.size} entries, expected $expectedEntries"
            }
            seen.forEach { entry ->
                require(entry.size > 0L) { "The ZIP entry ${entry.name} is empty" }
            }
        }
    }
}
