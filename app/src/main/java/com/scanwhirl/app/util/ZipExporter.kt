package com.scanwhirl.app.util

import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.ExportAuthorization
import com.scanwhirl.app.store.ExportAuthorization.Route
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Packs several saved scans into one ZIP (Pro batch export). Each document
 * ships its real PDF under its own name; collisions get " (2)", " (3)".
 *
 * Every entry is authorized by [ExportAuthorization] before the archive exists and
 * its bytes are re-checked against the authorization while it is written. One refused
 * document refuses the whole archive: a shorter ZIP is never reported as the batch.
 */
object ZipExporter {

    fun export(docs: List<ScanDocument>, outFile: File) {
        require(docs.isNotEmpty()) { "No scans to export" }
        val usable = docs.filter { it.pdfFile.isFile && it.pdfFile.length() > 0L }
        val items = if (usable.isEmpty()) {
            emptyList()
        } else {
            ExportAuthorization.documentItems(usable, Route.ZIP_EXPORT)
        }
        exportItems(items, outFile)
    }

    /**
     * Writes [entries] (file to display name) into [outFile]. Every entry is stored under its
     * sanitised display name; names that collide (ignoring case) are numbered before the
     * extension. Missing files are skipped. H2-1: the library keeps every PDF as `scan.pdf`,
     * so callers pass the document's own name, never the stored file's.
     */
    fun exportFiles(entries: List<Pair<File, String>>, outFile: File) {
        val usable = entries.filter { it.first.isFile }
        if (usable.isEmpty()) {
            // Preserve the honest empty-archive refusal without writing a 22-byte ZIP.
            require(false) { "ZIP export produced no entries" }
        }
        val items = usable.map { (file, name) ->
            when (val decision = ExportAuthorization.authorizeFile(file, Route.ZIP_EXPORT)) {
                is ExportAuthorization.Decision.Allowed -> {
                    val proof = decision.proof as ExportAuthorization.Proof.Bytes
                    ExportAuthorization.Item(proof.file, name, proof.sha256, proof.size)
                }
                is ExportAuthorization.Decision.Refused ->
                    throw ExportAuthorization.RefusedException(decision, decision.reason.name)
            }
        }
        exportItems(items, outFile)
    }

    /** Entries the gate already authorized (documents, selected pages, verified scratch). */
    fun exportItems(items: List<ExportAuthorization.Item>, outFile: File) {
        outFile.parentFile?.mkdirs()
        val names = ExportNames.Allocator()
        var written = 0
        try {
            ZipOutputStream(outFile.outputStream()).use { zip ->
                for (item in items) {
                    if (!item.file.isFile) continue
                    val name = names.file(ExportNames.sanitizeFileName(item.displayName))
                    zip.putNextEntry(ZipEntry(name))
                    item.file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    check(item.file.length() == item.size) { "ZIP entry changed while exporting" }
                    check(Sha256.of(item.file).equals(item.sha256, ignoreCase = true)) {
                        "ZIP entry does not match its authorization"
                    }
                    written++
                }
            }
            // NEW-1: a closed empty ZipOutputStream still writes a 22-byte END record, so a
            // length check can never detect "nothing exported". Count the entries instead.
            require(written > 0) { "ZIP export produced no entries" }
        } catch (e: Exception) {
            // No empty or partial archive is left behind for a caller to report as a success.
            outFile.delete()
            throw e
        }
    }
}
