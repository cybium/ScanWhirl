package com.scanwhirl.app.store

import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.Durable
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * W7b-4: the digital page draft (manifest v2).
 *
 * A draft is the editable page list of a digital PDF: stable [pageId]s, the order, each page's
 * absolute rotation and crop/media geometry, the current selection and a bounded undo history.
 * Drag, delete, rotate and select write ONLY this manifest; the canonical PDF is not touched and
 * no replacement PDF exists until [com.scanwhirl.app.store.DigitalPages.saveCopy] runs. That is
 * the contract that keeps a drag from rebuilding a digital document from pixels.
 *
 * The base is pinned by generation + SHA-256 of the canonical PDF. Every load and every write
 * re-reads the live document and refuses with [DigitalDraftStale] when the base changed, so a
 * draft from before a Save/Replace can never overwrite the newer revision. The manifest is
 * replaced atomically and its `revision` counter is the compare-and-swap token: a writer whose
 * expected revision differs from disk gets [DigitalDraftStale] instead of a lost update.
 *
 * This class is deliberately lock-free; callers hold [LOCK].
 */
internal class DigitalDraftStore(filesDir: File) {

    class DigitalDraftStale(message: String) : IOException(message)
    class DigitalDraftDamaged(message: String) : IOException(message)

    /** One displayed page. [sourceIndex] is the base PDF page; [image] is a draft-owned photo. */
    data class Page(
        val id: String,
        val sourceIndex: Int?,
        val image: String?,
        val rotation: Int,
        val mediaBox: PageBox,
        val cropBox: PageBox,
        val kind: PageKind
    ) {
        val inserted: Boolean get() = sourceIndex == null
    }

    data class Snapshot(val changes: Int, val entries: List<Page>, val selection: Set<String>)

    data class Draft(
        val documentId: String,
        val baseGeneration: String,
        val baseSha256: String,
        val basePages: Int,
        val created: Long,
        val updated: Long,
        val changes: Int,
        val next: Int,
        val revision: Long,
        val entries: List<Page>,
        val selection: Set<String>,
        val history: List<Snapshot>
    ) {
        val pageIds: List<String> get() = entries.map { it.id }
        fun page(id: String): Page? = entries.firstOrNull { it.id == id }

        /** Compared against the live document; stale means refuse, never "assume unchanged". */
        fun matches(doc: ScanDocument): Boolean =
            doc.contentKind == com.scanwhirl.app.model.ContentKind.DIGITAL &&
                doc.contentGeneration == baseGeneration && doc.contentSha256 == baseSha256 &&
                doc.pageCount == basePages
    }

    private val root = File(filesDir, DigitalStorage.DRAFTS)

    fun folderOf(id: String): File = File(root, id)
    fun fileOf(id: String, name: String): File = File(folderOf(id), name)

    fun exists(id: String): Boolean = File(folderOf(id), MANIFEST).isFile

    /** Reads + validates the manifest. Null means "no draft" (not damage). */
    fun load(id: String): Draft? {
        requireSafeId(id)
        val file = File(folderOf(id), MANIFEST)
        if (!file.isFile) return null
        val lines = try {
            DigitalStorage.boundedLines(file, MAX_MANIFEST_BYTES)
        } catch (e: Exception) {
            throw DigitalDraftDamaged("The page draft cannot be read")
        }
        try {
            return parse(id, lines)
        } catch (e: DigitalDraftStale) {
            throw e
        } catch (e: Exception) {
            throw DigitalDraftDamaged("The page draft is damaged")
        }
    }

    /** Creates the first revision from the live page manifest. Caller checked the document. */
    fun create(doc: ScanDocument): Draft {
        require(doc.contentKind == com.scanwhirl.app.model.ContentKind.DIGITAL)
        val generation = doc.contentGeneration
            ?: throw DigitalDraftDamaged("The document has no revision")
        val sha = doc.contentSha256 ?: throw DigitalDraftDamaged("The document has no digest")
        if (doc.pageRefs.isEmpty()) throw DigitalDraftDamaged("The document has no pages")
        val now = System.currentTimeMillis()
        val entries = doc.pageRefs.map { ref ->
            Page(ref.id, ref.index, null, ref.rotation, ref.mediaBox, ref.cropBox, ref.kind)
        }
        val draft = Draft(doc.id, generation, sha, doc.pageCount, now, now, 0, 0, NEW_REVISION,
            entries, emptySet(), emptyList())
        write(draft, expectedRevision = null)
        return requireNotNull(load(doc.id)) { "The page draft was not saved" }
    }

    /**
     * Applies [transform] to the on-disk draft, pushing the previous state onto the undo stack.
     * The on-disk revision must equal [expectedRevision]; otherwise [DigitalDraftStale].
     */
    fun update(
        doc: ScanDocument,
        expectedRevision: Long,
        transform: (Draft) -> Draft
    ): Draft {
        val current = loadedAndChecked(doc)
        if (current.revision != expectedRevision) throw DigitalDraftStale(STALE_REVISION)
        val changed = transform(current)
        val bounded = changed.copy(
            updated = System.currentTimeMillis(),
            changes = maxOf(changed.changes, current.changes + 1),
            history = (current.history + Snapshot(current.changes, current.entries, current.selection))
                .takeLast(MAX_UNDO)
        )
        validate(bounded)
        write(bounded, expectedRevision = current.revision)
        return requireNotNull(load(doc.id)) { "The page draft was not saved" }
    }

    /** Restores the exact previous page list + selection. Never rewinds [Draft.next]. */
    fun undo(doc: ScanDocument, expectedRevision: Long): Draft {
        val current = loadedAndChecked(doc)
        if (current.revision != expectedRevision) throw DigitalDraftStale(STALE_REVISION)
        val previous = current.history.lastOrNull()
            ?: throw DigitalDraftDamaged("There is nothing to undo")
        val restored = current.copy(
            entries = previous.entries,
            selection = previous.selection,
            changes = previous.changes,
            history = current.history.dropLast(1),
            updated = System.currentTimeMillis()
        )
        validate(restored)
        write(restored, expectedRevision = current.revision)
        return requireNotNull(load(doc.id)) { "The page draft was not saved" }
    }

    /** Deletes one draft. Renamed aside first so an interrupted discard is swept, never half-live. */
    fun discard(id: String) {
        if (!isSafeId(id)) return
        val dir = folderOf(id)
        if (!dir.exists()) return
        val hidden = File(root, "$DISCARD_PREFIX$id-${UUID.randomUUID().toString().take(8)}")
        if (!dir.renameTo(hidden)) {
            dir.deleteRecursively()
            return
        }
        Durable.syncDir(root)
        hidden.deleteRecursively()
        Durable.syncDir(root)
    }

    fun removeDiscardLeftovers() {
        root.listFiles { f -> f.isDirectory && f.name.startsWith(DISCARD_PREFIX) }
            ?.forEach { it.deleteRecursively() }
    }

    /** Copies a picked photo into the draft as a bounded JPEG page; never leaves a partial file. */
    fun stagePhoto(id: String, source: File, next: Int): Page {
        require(source.isFile && source.length() in 1..MAX_PHOTO_BYTES) {
            "That photo can't be read"
        }
        val dir = folderOf(id).apply { mkdirs() }
        val name = "ins_$next.jpg"
        val out = File(dir, name)
        if (out.exists()) throw IOException("A page image is already staged")
        val bitmap = decodePhoto(source)
        val width = bitmap.width
        val height = bitmap.height
        try {
            if (width.toLong() * height > MAX_PHOTO_PIXELS) throw IOException("That photo is too large")
            Durable.writeFile(out, com.scanwhirl.app.util.ImageTools.encodeJpeg(bitmap, 92))
        } catch (e: Exception) {
            out.delete()
            throw e
        } finally {
            bitmap.recycle()
        }
        val (pageWidth, pageHeight) = com.scanwhirl.app.util.PdfGenerator.sizeInPoints(width, height)
        val box = PageBox(0.0, 0.0, pageWidth.toDouble(), pageHeight.toDouble())
        return Page(UUID.randomUUID().toString(), null, name, 0, box, box, PageKind.IMAGE)
    }

    fun deleteStagedPhoto(id: String, name: String) {
        if (!PHOTO_NAME.matches(name)) return
        File(folderOf(id), name).delete()
    }

    /** Decodes at a bounded sample so a hostile 50 MP photo cannot exhaust the heap. */
    private fun decodePhoto(source: File): android.graphics.Bitmap {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("That photo can't be read")
        var sample = 1
        var width = bounds.outWidth
        var height = bounds.outHeight
        while (width / sample > MAX_PHOTO_SIDE || height / sample > MAX_PHOTO_SIDE) sample *= 2
        if ((width / sample).toLong() * (height / sample) > MAX_PHOTO_PIXELS) {
            throw IOException("That photo is too large")
        }
        return try {
            android.graphics.BitmapFactory.decodeFile(source.path, android.graphics.BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }) ?: throw IOException("That photo can't be read")
        } catch (e: OutOfMemoryError) {
            throw IOException("That photo is too large", e)
        }
    }

    // ------------------------------------------------------------------ manifest

    private fun loadedAndChecked(doc: ScanDocument): Draft {
        val draft = load(doc.id) ?: throw DigitalDraftStale("There is no page draft")
        if (!draft.matches(doc)) throw DigitalDraftStale(STALE_BASE)
        return draft
    }

    private fun write(draft: Draft, expectedRevision: Long?) {
        requireSafeId(draft.documentId)
        validate(draft)
        val dir = folderOf(draft.documentId).apply { mkdirs() }
        val onDisk = File(dir, MANIFEST)
        if (expectedRevision == null) {
            if (onDisk.exists()) throw DigitalDraftStale("A page draft already exists")
        } else {
            val current = if (onDisk.isFile) {
                DigitalStorage.boundedLines(onDisk, MAX_MANIFEST_BYTES)
                    .firstOrNull { it.startsWith("revision=") }?.substringAfter('=')?.toLongOrNull()
            } else null
            if (current != expectedRevision) throw DigitalDraftStale(STALE_REVISION)
        }
        val text = buildString {
            appendLine(HEADER)
            appendLine("document=${draft.documentId}")
            appendLine("generation=${draft.baseGeneration}")
            appendLine("sha=${draft.baseSha256}")
            appendLine("basePages=${draft.basePages}")
            appendLine("created=${draft.created}")
            appendLine("updated=${draft.updated}")
            appendLine("changes=${draft.changes}")
            appendLine("next=${draft.next}")
            appendLine("revision=${draft.revision}")
            appendLine("selection=${csv(draft.selection)}")
            draft.history.forEach { snapshot ->
                append("u=").append(snapshot.changes).append(';').append(csv(snapshot.selection))
                    .append(';').append(snapshot.entries.joinToString("|") { encodePage(it) })
                    .append('\n')
            }
            draft.entries.forEach { append("p=").append(encodePage(it)).append('\n') }
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_MANIFEST_BYTES) {
            throw IOException("The page draft is too large")
        }
        // Only the revision bump makes the new manifest authoritative.
        val nextRevision = maxOf(draft.revision, expectedRevision ?: NEW_REVISION - 1) + 1
        val withRevision = text.replaceFirst("\nrevision=${draft.revision}\n", "\nrevision=$nextRevision\n")
        Durable.atomicWriteText(onDisk, withRevision)
        prune(draft.documentId, draft)
    }

    private fun parse(id: String, lines: List<String>): Draft {
        if (lines.firstOrNull() != HEADER) throw DigitalDraftDamaged("Unknown draft version")
        var document: String? = null
        var generation: String? = null
        var sha: String? = null
        var basePages = -1
        var created = 0L
        var updated = 0L
        var changes = -1
        var next = -1
        var revision = -1L
        var selection: Set<String> = emptySet()
        val entries = ArrayList<Page>()
        val history = ArrayList<Snapshot>()
        for (line in lines.drop(1)) {
            if (line.isBlank()) continue
            when {
                line.startsWith("p=") -> entries += decodePage(line.removePrefix("p="))
                line.startsWith("u=") -> {
                    val parts = line.removePrefix("u=").split(';', limit = 3)
                    if (parts.size != 3) throw DigitalDraftDamaged("Draft undo")
                    val snapChanges = parts[0].toIntOrNull() ?: throw DigitalDraftDamaged("Draft undo changes")
                    val snapSelection = decodeCsv(parts[1])
                    val snapEntries = parts[2].split('|').map { decodePage(it) }
                    history += Snapshot(snapChanges, snapEntries, snapSelection)
                }
                else -> {
                    val key = line.substringBefore('=')
                    val value = line.substringAfter('=', "")
                    when (key) {
                        "document" -> document = value
                        "generation" -> generation = value
                        "sha" -> sha = value
                        "basePages" -> basePages = value.toIntOrNull() ?: throw DigitalDraftDamaged("Draft base pages")
                        "created" -> created = value.toLongOrNull() ?: throw DigitalDraftDamaged("Draft created")
                        "updated" -> updated = value.toLongOrNull() ?: throw DigitalDraftDamaged("Draft updated")
                        "changes" -> changes = value.toIntOrNull() ?: throw DigitalDraftDamaged("Draft changes")
                        "next" -> next = value.toIntOrNull() ?: throw DigitalDraftDamaged("Draft next")
                        "revision" -> revision = value.toLongOrNull() ?: throw DigitalDraftDamaged("Draft revision")
                        "selection" -> selection = decodeCsv(value)
                        else -> throw DigitalDraftDamaged("Unknown draft key $key")
                    }
                }
            }
        }
        if (document != id || !isSafeId(id)) throw DigitalDraftDamaged("Draft document mismatch")
        if (generation == null || !DigitalStorage.token(generation)) throw DigitalDraftDamaged("Draft base generation")
        if (sha == null || !SHA.matches(sha)) throw DigitalDraftDamaged("Draft base digest")
        if (basePages !in 1..DigitalStorage.MAX_PAGES) throw DigitalDraftDamaged("Draft base pages")
        if (created <= 0 || updated < created || changes < 0 || next < 0 || revision < 1) {
            throw DigitalDraftDamaged("Draft counters")
        }
        val draft = Draft(id, generation, sha, basePages, created, updated, changes, next, revision,
            entries, selection, history)
        validate(draft)
        return draft
    }

    private fun encodePage(page: Page): String = listOf(
        page.sourceIndex?.toString() ?: "-",
        page.id,
        page.rotation.toString(),
        page.kind.name,
        boxText(page.mediaBox),
        boxText(page.cropBox),
        page.image ?: "-"
    ).joinToString("\t")

    private fun decodePage(text: String): Page {
        val a = text.split('\t')
        if (a.size != 7) throw DigitalDraftDamaged("Draft page")
        val source = a[0].takeUnless { it == "-" }?.toIntOrNull()
        val image = a[6].takeUnless { it == "-" }
        return Page(
            id = a[1],
            sourceIndex = source,
            image = image,
            rotation = a[2].toIntOrNull() ?: throw DigitalDraftDamaged("Draft rotation"),
            kind = PageKind.valueOf(a[3]),
            mediaBox = parseBox(a[4]),
            cropBox = parseBox(a[5])
        )
    }

    private fun validate(draft: Draft) {
        if (draft.entries.size !in 1..DigitalStorage.MAX_PAGES) throw DigitalDraftDamaged("Draft page count")
        if (draft.entries.map { it.id }.toSet().size != draft.entries.size) throw DigitalDraftDamaged("Draft page identity")
        if (!draft.selection.all { id -> draft.entries.any { it.id == id } }) throw DigitalDraftDamaged("Draft selection")
        draft.entries.forEach { validatePage(draft, it) }
        if (draft.history.size > MAX_UNDO) throw DigitalDraftDamaged("Draft undo depth")
        draft.history.forEach { snapshot ->
            if (snapshot.changes < 0 || snapshot.entries.isEmpty()) throw DigitalDraftDamaged("Draft undo state")
            if (!snapshot.selection.all { id -> snapshot.entries.any { it.id == id } }) {
                throw DigitalDraftDamaged("Draft undo selection")
            }
            snapshot.entries.forEach { validatePage(draft, it) }
        }
    }

    private fun validatePage(draft: Draft, page: Page) {
        if (!TOKEN.matches(page.id)) throw DigitalDraftDamaged("Draft page id")
        if (page.rotation !in ROTATIONS) throw DigitalDraftDamaged("Draft rotation")
        for (box in listOf(page.mediaBox, page.cropBox)) {
            if (!listOf(box.left, box.bottom, box.right, box.top).all { it.isFinite() && kotlin.math.abs(it) <= 1_000_000.0 })
                throw DigitalDraftDamaged("Draft page box")
            if (box.right <= box.left || box.top <= box.bottom) throw DigitalDraftDamaged("Draft page box")
        }
        if (page.cropBox.left < page.mediaBox.left || page.cropBox.bottom < page.mediaBox.bottom ||
            page.cropBox.right > page.mediaBox.right || page.cropBox.top > page.mediaBox.top) {
            throw DigitalDraftDamaged("Draft crop outside the media box")
        }
        if (page.sourceIndex == null) {
            val image = page.image ?: throw DigitalDraftDamaged("Inserted page has no image")
            if (!PHOTO_NAME.matches(image)) throw DigitalDraftDamaged("Draft image name")
            val file = fileOf(draft.documentId, image)
            if (!file.isFile || file.length() !in 1..MAX_PHOTO_BYTES) {
                throw DigitalDraftDamaged("Draft image is missing")
            }
            if (page.kind != PageKind.IMAGE) throw DigitalDraftDamaged("Draft image kind")
        } else {
            if (page.sourceIndex !in 0 until draft.basePages) throw DigitalDraftDamaged("Draft source page")
            if (page.image != null) throw DigitalDraftDamaged("Draft base page has an image")
        }
    }

    /** Removes `ins_*` files no entry or undo snapshot references. */
    private fun prune(id: String, draft: Draft) {
        val referenced = (draft.entries + draft.history.flatMap { it.entries })
            .mapNotNull { it.image }.toSet()
        folderOf(id).listFiles { f -> PHOTO_NAME.matches(f.name) && f.name !in referenced }
            ?.forEach { it.delete() }
    }

    private fun requireSafeId(id: String) {
        if (!isSafeId(id)) throw DigitalDraftDamaged("Unsafe draft id")
    }

    private fun isSafeId(id: String) = SAFE_ID.matches(id)

    private fun csv(values: Set<String>) = if (values.isEmpty()) "-" else values.joinToString(",")

    private fun decodeCsv(value: String): Set<String> =
        if (value == "-" || value.isEmpty()) emptySet() else value.split(',').toSet()

    private fun boxText(box: PageBox) = listOf(box.left, box.bottom, box.right, box.top)
        .joinToString(",") { it.toString() }

    private fun parseBox(text: String): PageBox {
        val a = text.split(',').map { it.toDouble() }
        if (a.size != 4) throw DigitalDraftDamaged("Draft box")
        return PageBox(a[0], a[1], a[2], a[3])
    }

    companion object {
        /** Serialises every digital draft read/write with the raster draft lock's discipline. */
        internal val LOCK = Any()

        internal const val MAX_MANIFEST_BYTES = 4L * 1024 * 1024
        internal const val MAX_UNDO = 20
        internal const val MAX_PHOTO_BYTES = 24L * 1024 * 1024
        internal const val MAX_PHOTO_SIDE = 4096
        internal const val MAX_PHOTO_PIXELS = 16_000_000L
        private const val NEW_REVISION = 0L
        private const val HEADER = "scanwhirl-digital-draft-v2"
        private const val MANIFEST = "draft.v2"
        private const val DISCARD_PREFIX = ".discard-"
        internal const val STALE_REVISION = "The page draft changed during the edit"
        internal const val STALE_BASE = "The PDF changed after this edit started"
        private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val TOKEN = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
        private val SHA = Regex("^[0-9a-f]{64}$")
        private val PHOTO_NAME = Regex("^ins_\\d+\\.jpg$")
        private val ROTATIONS = setOf(0, 90, 180, 270)
    }
}
