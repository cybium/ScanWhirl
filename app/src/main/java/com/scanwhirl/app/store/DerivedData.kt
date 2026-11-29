package com.scanwhirl.app.store

import android.content.Context
import com.scanwhirl.app.util.Durable
import java.io.File
import java.io.IOException

/**
 * The one registry of every derived-data root a document can leave outside its authoritative
 * folder: thumbnails, OCR text/index, rendered page caches, digital previews, the digital search
 * index, unlocked-preview PDFs, and export/share scratch.
 *
 * The independent reviews kept finding one class of leak: a document was deleted (or moved to the
 * Vault) but one of these plaintext derivatives stayed behind because each producer knew only its
 * own path. Every producer must name its root here instead of hard-coding it, and every
 * delete/Trash path must call [purge] rather than deleting one path by hand.
 *
 * A Vault/protect transition is different: it must call [dropDigitalDerivedCaches] only. The
 * user's saved OCR text and geometry are not caches; they are the corrections the OCR Editor
 * saved, and they are removed only when the document itself is deleted or purged.
 *
 * [sweepOrphans] is the cold-start safety net: a derived root whose document has no authority
 * anywhere (library, Trash, draft, escrow, Vault, digital roots) is deleted. It is conservative:
 * an id that cannot be parsed, or a root that might belong to a live document, is kept.
 *
 * The document's own folder (`documents/<id>/page_*.jpg`, `scan.pdf`) is NOT derived data and is
 * never deleted here; only its recognisable OCR files are, because they are plaintext copies of
 * its words.
 */
class DerivedData(context: Context) {

    data class PurgeResult(val removed: Int, val failed: List<File>) {
        val complete: Boolean get() = failed.isEmpty()
    }

    private val app = context.applicationContext
    private val filesRoot: File = app.filesDir.canonicalFile
    private val cacheRoot: File = app.cacheDir.canonicalFile

    companion object {
        const val THUMBS = "thumbnails"
        const val PAGE_CACHE = "pages"
        const val DIGITAL_PREVIEWS = "digital_previews"
        const val DIGITAL_INDEX = "digital_index_v1"
        const val SHARE = "share"
        const val EXPORTS = "exports"
        const val TOOLS = "tools"
        const val BATCH = "batch"
        const val OCR_CACHE = "ocr"

        private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")

        private fun requireId(docId: String): String {
            require(SAFE_ID.matches(docId)) { "Unsafe document id" }
            return docId
        }
    }

    /**
     * Every path [purge] owns for [docId], in deletion order. Safe to call from a producer that
     * wants to write a derivative at the same path the rest of the app will purge.
     */
    fun rootsFor(docId: String): List<File> {
        requireId(docId)
        return listOf(
            // Page thumbnails (on-disk caches; PageThumbLoader's memory cache is not persisted).
            File(cacheRoot, "$THUMBS/$docId"),
            File(cacheRoot, "$PAGE_CACHE/$docId"),
            File(cacheRoot, "page_jpegs/$docId"),
            // Digital reader images and the W7b-3 plaintext search index.
            File(cacheRoot, "$DIGITAL_PREVIEWS/$docId"),
            File(filesRoot, "$DIGITAL_INDEX/$docId"),
            File(filesRoot, "$DIGITAL_INDEX/$docId.tmp"),
            // Unlocked previews (root and FileProvider tree) and their fingerprint stamps.
            File(cacheRoot, "preview_$docId.pdf"),
            File(cacheRoot, "preview_$docId.fp"),
            File(cacheRoot, "documents/preview_$docId.pdf"),
            File(cacheRoot, "documents/preview_$docId.fp"),
            // Share/export scratch. New producers must key their folder by the document id so this
            // registry can reclaim it; older unkeyed token folders are reclaimed by age.
            File(cacheRoot, "$SHARE/$docId"),
            File(cacheRoot, "documents/$SHARE/$docId"),
            File(cacheRoot, "$EXPORTS/$docId"),
            File(cacheRoot, "documents/$EXPORTS/$docId"),
            File(cacheRoot, "documents/$TOOLS/$docId"),
            File(cacheRoot, "documents/$BATCH/$docId"),
            File(cacheRoot, "$OCR_CACHE/$docId"),
            // OCR text/geometry inside the live document folder: derived from its pixels, so it
            // must not survive a permanent delete or a Trash purge. Protect/Vault does NOT come
            // here: the user's OCR corrections survive that transition (see dropDigitalDerivedCaches).
            File(filesRoot, "documents/$docId/ocr.txt"),
            File(filesRoot, "documents/$docId/ocr.txt.tmp"),
            File(filesRoot, "documents/$docId/ocr_geo.txt"),
            File(filesRoot, "documents/$docId/ocr_geo.txt.tmp"),
            File(filesRoot, "documents/$docId/ocr_pending")
        )
    }

    /**
     * Deletes every derived root of [docId]. Use only when the document itself is deleted or
     * purged (permanent delete, Trash purge, import-discard expiry). A Vault/protect transition
     * must use [dropDigitalDerivedCaches]: the saved OCR is user data, not a cache.
     */
    fun purge(docId: String): PurgeResult {
        val result = purgePaths(rootsFor(docId))
        queueFailure(docId)?.let { return result.copy(failed = result.failed + it) }
        return result
    }

    /**
     * W7b-3 / W7b-7 compatibility alias, exactly the name those lanes call. It removes the digital
     * preview cache, the digital text index, and any unlocked preview PDF — and nothing
     * authoritative. ScanRepository should keep its one-line wrapper with this name:
     *
     *     internal fun dropDigitalDerivedCaches(id: String) =
     *         DerivedData(context).dropDigitalDerivedCaches(id)
     */
    fun dropDigitalDerivedCaches(docId: String): PurgeResult {
        requireId(docId)
        return purgePaths(
            listOf(
                File(cacheRoot, "$DIGITAL_PREVIEWS/$docId"),
                File(filesRoot, "$DIGITAL_INDEX/$docId"),
                File(filesRoot, "$DIGITAL_INDEX/$docId.tmp"),
                File(cacheRoot, "preview_$docId.pdf"),
                File(cacheRoot, "preview_$docId.fp"),
                File(cacheRoot, "documents/preview_$docId.pdf"),
                File(cacheRoot, "documents/preview_$docId.fp")
            )
        )
    }

    /**
     * Cold-start orphan sweep. Deletes only roots that are unambiguously per-document and whose id
     * has no authority anywhere. Unknown names and any error are kept (fail closed).
     *
     * @return how many roots were removed.
     */
    fun sweepOrphans(isLive: (String) -> Boolean = ::hasAuthority): Int {
        var removed = 0
        val perDocRoots = listOf(
            File(cacheRoot, THUMBS),
            File(cacheRoot, "thumbs"),
            File(cacheRoot, PAGE_CACHE),
            File(cacheRoot, "page_jpegs"),
            File(cacheRoot, DIGITAL_PREVIEWS),
            File(filesRoot, DIGITAL_INDEX)
        )
        perDocRoots.forEach { root ->
            root.listFiles()?.forEach { entry ->
                val id = entry.name.removeSuffix(".tmp")
                if (!SAFE_ID.matches(id)) return@forEach
                val live = try {
                    isLive(id)
                } catch (_: Exception) {
                    true
                }
                if (!live && delete(entry)) removed++
            }
        }
        // Unlocked previews live as flat `preview_<id>.pdf|.fp` files in two cache folders.
        listOf(cacheRoot, File(cacheRoot, "documents")).forEach { dir ->
            dir.listFiles()?.forEach { entry ->
                val name = entry.name
                if (!name.startsWith("preview_")) return@forEach
                val id = name.removePrefix("preview_").substringBefore('.')
                if (!SAFE_ID.matches(id)) return@forEach
                val live = try {
                    isLive(id)
                } catch (_: Exception) {
                    true
                }
                if (!live && delete(entry)) removed++
            }
        }
        return removed
    }

    /**
     * Conservative authority check used by [sweepOrphans]. Returns true when the id exists in any
     * place that may still need its derived data, or when the check itself is uncertain.
     */
    fun hasAuthority(docId: String): Boolean {
        if (!SAFE_ID.matches(docId)) return true
        if (File(filesRoot, "documents/$docId").isDirectory) return true
        if (File(filesRoot, "drafts/$docId").isDirectory) return true
        if (File(filesRoot, "vault2/$docId").exists()) return true
        if (hasPrefixedEntry(File(filesRoot, "vault2"), docId)) return true
        if (File(filesRoot, "import_discard/$docId").exists()) return true
        if (hasPrefixedEntry(File(filesRoot, "import_discard"), docId)) return true
        if (File(filesRoot, ".vault_pending_purge/$docId").exists()) return true
        if (File(filesRoot, ".vault_pending_purge/.digital-$docId").exists()) return true
        val digitalRoots = listOf(
            "digital_documents_v1",
            "digital_trash_v1",
            "digital_import_discard_v1",
            "digital_staging_v1",
            "digital_drafts_v1",
            "digital_protect_v1"
        )
        if (digitalRoots.any { File(filesRoot, "$it/$docId").exists() }) return true
        // Ordinary Trash keys are `<id>~<n>`; escrow keys are `<id>--<uuid>`.
        if (hasPrefixedEntry(File(filesRoot, "trash"), docId)) return true
        return false
    }

    private fun hasPrefixedEntry(root: File, docId: String): Boolean {
        val children = root.listFiles() ?: return false
        return children.any {
            it.name == docId || it.name.startsWith("$docId~") || it.name.startsWith("$docId--")
        }
    }

    private fun purgePaths(paths: List<File>): PurgeResult {
        var removed = 0
        val failed = ArrayList<File>()
        paths.forEach { path ->
            if (!path.exists()) return@forEach
            if (delete(path)) {
                removed++
            } else {
                failed += path
            }
        }
        return PurgeResult(removed, failed)
    }

    /** Removes [docId] from the shared OCR queue so a deleted document is never re-indexed. */
    private fun queueFailure(docId: String): File? {
        val queue = File(filesRoot, "ocr_pending_queue.txt")
        if (!queue.isFile) return null
        return try {
            val lines = queue.readLines()
            if (lines.none { it.trim() == docId }) return null
            Durable.atomicWriteText(queue, lines.filter { it.trim() != docId }.joinToString("\n"))
            Durable.syncDir(filesRoot)
            null
        } catch (_: Exception) {
            queue
        }
    }

    /**
     * Deletes only an owned tree under the app's files/cache roots. A link or a path outside them
     * is refused and reported as still present, so a crafted id can never delete another app's data.
     */
    private fun delete(path: File): Boolean {
        val canonical = try {
            path.canonicalFile
        } catch (_: IOException) {
            return false
        }
        if (!isUnder(canonical, cacheRoot) && !isUnder(canonical, filesRoot)) return false
        if (canonical != path.absoluteFile) return false
        return try {
            if (canonical.isDirectory) {
                DigitalStorage.deleteOwnedTree(canonical) && !canonical.exists()
            } else {
                canonical.delete() || !canonical.exists()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun isUnder(file: File, root: File): Boolean {
        val path = file.path
        val base = root.path
        return path == base || path.startsWith(base + File.separator)
    }
}
