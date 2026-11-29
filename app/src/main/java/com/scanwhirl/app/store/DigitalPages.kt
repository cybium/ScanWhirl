package com.scanwhirl.app.store

import android.content.Context
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.OutputNames
import com.scanwhirl.app.util.PdfGenerator
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.pdfengine.DigitalPdfEngine
import com.scanwhirl.app.util.pdfengine.DigitalPdfHandle
import com.scanwhirl.app.store.DigitalDraftStore.Draft
import com.scanwhirl.app.store.DigitalDraftStore.Page
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * W7b-4: the digital page operations behind J5's Organize screen.
 *
 * Every page edit is a draft edit ([DigitalDraftStore]); the canonical PDF is untouched until
 * [saveCopy] or [replace] rebuilds a fresh page graph through [DigitalPdfEngine]. The engine
 * runs in the contained `:pdfengine` process in production; this class never parses, renders or
 * writes a PDF itself. Digital pages keep their selectable text; only an explicitly inserted
 * photo page or a raster merge page is an image page, and its neighbours are never flattened.
 *
 * Split is a crash-durable group: all parts are built and verified in a hidden staging folder,
 * a sealed journal lists every output identity, then the parts are renamed one by one. Recovery
 * either completes the whole group or removes only the exact outputs this group created.
 */
internal class DigitalPages internal constructor(private val repo: ScanRepository) {

    private val context: Context get() = repo.appContext()
    private val storage get() = repo.digitalStorage
    private fun drafts() = DigitalDraftStore(context.filesDir)

    // ------------------------------------------------------------------ draft (no PDF writes)

    /** The current draft, created from the live page manifest on first use. */
    suspend fun draft(id: String): Draft = withContext(Dispatchers.IO) {
        requirePagesEnabled()
        val doc = editableDocument(id)
        synchronized(DigitalDraftStore.LOCK) {
            val store = drafts()
            val existing = store.load(id)
            if (existing != null) {
                if (!existing.matches(doc)) throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
                existing
            } else {
                store.create(doc)
            }
        }
    }

    /** The draft if one exists; never writes. A stale draft is still returned for Discard. */
    suspend fun draftOrNull(id: String): Draft? = withContext(Dispatchers.IO) {
        synchronized(DigitalDraftStore.LOCK) { drafts().load(id) }
    }

    suspend fun reorder(id: String, expectedRevision: Long, pageIds: List<String>): Draft =
        withContext(Dispatchers.IO) {
            edit(id, expectedRevision) { draft ->
                if (pageIds.size != draft.entries.size || pageIds.toSet() != draft.entries.map { it.id }.toSet()) {
                    throw IOException("The page order is incomplete")
                }
                val byId = draft.entries.associateBy { it.id }
                draft.copy(entries = pageIds.map { byId.getValue(it) })
            }
        }

    /** Rotates one page. The crop box and the current selection are deliberately untouched. */
    suspend fun rotate(id: String, expectedRevision: Long, pageId: String, degrees: Int): Draft =
        withContext(Dispatchers.IO) {
            edit(id, expectedRevision) { draft ->
                if (degrees % 90 != 0) throw IOException("A page rotates in quarter turns")
                val entry = draft.page(pageId) ?: throw IOException("No such page")
                val rotation = ((entry.rotation + degrees) % 360 + 360) % 360
                draft.copy(entries = draft.entries.map { if (it.id == pageId) entry.copy(rotation = rotation) else it })
            }
        }

    /** Deletes pages. The last page can never be deleted. */
    suspend fun delete(id: String, expectedRevision: Long, pageIds: Collection<String>): Draft =
        withContext(Dispatchers.IO) {
            edit(id, expectedRevision) { draft ->
                val remove = pageIds.toSet()
                if (remove.isEmpty()) throw IOException("Choose at least one page")
                if (!remove.all { draft.page(it) != null }) throw IOException("No such page")
                val kept = draft.entries.filterNot { it.id in remove }
                if (kept.isEmpty()) throw IOException("Can't delete the last page")
                draft.copy(entries = kept, selection = draft.selection - remove)
            }
        }

    /** Inserts one photo page at [position] without touching any neighbouring digital page. */
    suspend fun insertPhoto(id: String, expectedRevision: Long, position: Int, photo: File): Draft =
        withContext(Dispatchers.IO) {
            requirePagesEnabled()
            val doc = editableDocument(id)
            val store = drafts()
            // The photo is copied into the draft before the manifest names it, so a crash leaves
            // an unreferenced `ins_*` file (pruned later), never a page pointing at nothing.
            val current = checkedDraft(id, expectedRevision, doc)
            val page = store.stagePhoto(id, photo, current.next)
            try {
                synchronized(DigitalDraftStore.LOCK) {
                    editLocked(doc, expectedRevision) { draft ->
                        if (draft.next != current.next) throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_REVISION)
                        val at = position.coerceIn(0, draft.entries.size)
                        draft.copy(
                            entries = draft.entries.toMutableList().also { it.add(at, page) },
                            next = draft.next + 1
                        )
                    }
                }
            } catch (e: Throwable) {
                // A processed page that never became part of a committed manifest is not authority.
                store.deleteStagedPhoto(id, page.image!!)
                throw e
            }
        }

    suspend fun select(id: String, expectedRevision: Long, pageIds: Set<String>): Draft =
        withContext(Dispatchers.IO) {
            edit(id, expectedRevision) { draft ->
                if (!pageIds.all { draft.page(it) != null }) throw IOException("No such page")
                draft.copy(selection = pageIds)
            }
        }

    suspend fun undo(id: String, expectedRevision: Long): Draft = withContext(Dispatchers.IO) {
        requirePagesEnabled()
        val doc = editableDocument(id)
        synchronized(DigitalDraftStore.LOCK) { drafts().undo(doc, expectedRevision) }
    }

    suspend fun discardDraft(id: String) = withContext(Dispatchers.IO) {
        synchronized(DigitalDraftStore.LOCK) { drafts().discard(id) }
    }

    // ------------------------------------------------------------------ publish a fresh graph

    /** Saves the draft as a new digital document; the original stays byte-identical. */
    suspend fun saveCopy(id: String, expectedRevision: Long, name: String?): ScanDocument =
        withContext(Dispatchers.IO) {
            requirePagesEnabled()
            val doc = editableDocument(id)
            val draft = checkedDraft(id, expectedRevision, doc)
            val outName = cleanName(name) ?: context.getString(com.scanwhirl.app.R.string.draft_edited_name, doc.name)
            val saved = buildAndPublish(doc, draft, draft.entries, outName, discard = true)
            saved
        }

    /**
     * Replaces the live document with the draft revision, but only while the live canonical
     * identity is still the one the draft was opened on. A stale draft is refused before any
     * rename; the old revision is kept in the digital Trash for [undoReplace].
     */
    suspend fun replace(id: String, expectedRevision: Long, name: String?): ScanDocument =
        withContext(Dispatchers.IO) {
            requirePagesEnabled()
            val doc = editableDocument(id)
            val draft = checkedDraft(id, expectedRevision, doc)
            val outName = cleanName(name) ?: doc.name
            val token = UUID.randomUUID().toString()
            val generation = UUID.randomUUID().toString()
            val stagingRoot = storage.root(DigitalStorage.STAGING)
            val stage = File(stagingRoot, "$REPLACE_PREFIX$token")
            if (stage.exists()) throw IOException("Digital staging is busy")
            if (!stage.mkdir()) throw IOException("Not enough storage for this save")
            val workDir = workDir("replace")
            val work = File(workDir, "work.pdf")
            var committed = false
            var baseMoved = false
            try {
                repo.openDigitalEngine().use { engine ->
                    buildGraph(engine, doc, draft.entries, work)
                    storage.writeVerified(
                        stage, work, outName, generation, repo::copyDigitalStagePdf,
                        verify = { pdf -> verifyGraph(engine, pdf, draft.entries) },
                        extras = listOf(
                            "replaced_generation=${doc.contentGeneration}",
                            "replaced_token=$token"
                        )
                    )
                }
                val built = DigitalStorage.verify(stage) ?: throw IOException("The new revision did not verify")
                val identity = DigitalStorage.identity(stage) ?: throw IOException("The new revision did not verify")
                Durable.atomicWriteText(File(stage, REPLACE_MARKER), buildString {
                    appendLine(REPLACE_HEADER)
                    appendLine("document=$id")
                    appendLine("token=$token")
                    appendLine("old_generation=${doc.contentGeneration}")
                    appendLine("old_sha=${doc.contentSha256}")
                    appendLine("new_generation=${built.contentGeneration}")
                    appendLine("new_sha=${built.contentSha256}")
                })
                Durable.syncDir(stage)
                OpFaults.at("digital:replace:staged")
                committed = repo.withDigitalWriter {
                    val live = liveDir(id) ?: throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
                    val current = DigitalStorage.read(live) ?: DigitalStorage.verify(live)
                        ?: throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
                    if (current.contentGeneration != doc.contentGeneration ||
                        current.contentSha256 != doc.contentSha256) {
                        throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
                    }
                    if (DigitalStorage.identity(stage) != identity || DigitalStorage.read(stage) == null) {
                        throw IOException("The new revision changed before it was saved")
                    }
                    val trashRoot = storage.root(DigitalStorage.TRASH)
                    val key = repo.freeDigitalTrashKey(id)
                    val trashed = File(trashRoot, key)
                    try {
                        Durable.atomicWriteText(
                            File(live, ScanRepository.TRASH_MARKER),
                            repo.digitalTrashMarker(id, System.currentTimeMillis(), token)
                        )
                        Durable.syncDir(live)
                    } catch (_: Exception) {
                        // Best effort: recovery can still finish from the Replace marker.
                    }
                    OpFaults.at("digital:replace:before_trash_rename")
                    ensureNotInterrupted()
                    if (!live.renameTo(trashed)) throw IOException("Could not keep the previous version")
                    baseMoved = true
                    Durable.syncDir(live.parentFile!!)
                    Durable.syncDir(trashRoot)
                    OpFaults.at("digital:replace:trashed")
                    repo.resolveNameBeforePublish(stage)
                    OpFaults.at("digital:replace:before_rename")
                    ensureNotInterrupted()
                    if (!stage.renameTo(live)) throw IOException("Could not save the new version")
                    Durable.syncDir(live.parentFile!!)
                    Durable.syncDir(stagingRoot)
                    OpFaults.at("digital:replace:renamed")
                    File(live, REPLACE_MARKER).delete()
                    Durable.syncDir(live)
                    OpFaults.at("digital:replace:finished")
                    true
                }
                if (!committed) throw IOException("Could not save the new version")
                DerivedData(context).dropDigitalDerivedCaches(id)
                synchronized(DigitalDraftStore.LOCK) { drafts().discard(id) }
                DigitalStorage.read(File(storage.existingRoot(DigitalStorage.LIVE), id))
                    ?: DigitalStorage.verify(File(storage.existingRoot(DigitalStorage.LIVE), id))
                    ?: throw IOException("The saved revision is unavailable")
            } catch (e: Exception) {
                // Before the base moves the live document is still authority: a stale draft must
                // leave no staging behind. After the move the sealed new revision is the only
                // roll-forward source, so startup recovery owns it.
                if (!committed && !baseMoved) DigitalStorage.deleteOwnedTree(stage)
                throw e
            } finally {
                DigitalStorage.deleteOwnedTree(workDir)
            }
        }

    /**
     * Restores the exact previous revision of a replaced document. The new revision is kept in
     * the digital Trash; the old folder is renamed back with its original PDF, manifest and
     * generation, so the bytes are the pre-Replace bytes, not a re-save.
     */
    suspend fun undoReplace(id: String): ScanDocument = withContext(Dispatchers.IO) {
        requirePagesEnabled()
        val restored = repo.withDigitalWriter {
            val live = liveDir(id) ?: throw IOException("The document is not in the library")
            DigitalStorage.read(live) ?: DigitalStorage.verify(live)
                ?: throw IOException("The document is unavailable")
            val lines = DigitalStorage.boundedLines(File(live, DigitalStorage.META), DigitalStorage.MAX_META_BYTES)
            val token = lines.firstOrNull { it.startsWith("replaced_token=") }?.substringAfter('=')
                ?.takeIf { DigitalStorage.token(it) } ?: throw IOException("This save can't be undone")
            val oldGeneration = lines.firstOrNull { it.startsWith("replaced_generation=") }?.substringAfter('=')
                ?: throw IOException("This save can't be undone")
            val previous = repo.listTrash().firstOrNull {
                it.document.contentKind == ContentKind.DIGITAL && it.originalId == id &&
                    it.previousToken == token
            } ?: throw IOException("The previous version is no longer in Trash")
            if (previous.document.contentGeneration != oldGeneration) {
                throw IOException("The previous version is not the one this save replaced")
            }
            val trashRoot = storage.root(DigitalStorage.TRASH)
            val key = repo.freeDigitalTrashKey(id)
            val moved = File(trashRoot, key)
            Durable.atomicWriteText(
                File(live, ScanRepository.TRASH_MARKER),
                repo.digitalTrashMarker(id, System.currentTimeMillis(), null)
            )
            OpFaults.at("digital:undo:before_move")
            ensureNotInterrupted()
            if (!live.renameTo(moved)) throw IOException("Could not keep the current version")
            Durable.syncDir(live.parentFile!!)
            Durable.syncDir(trashRoot)
            OpFaults.at("digital:undo:moved")
            val back = repo.restoreFromTrash(previous.key)
            if (back.contentGeneration != oldGeneration || back.contentSha256 != previous.document.contentSha256) {
                throw IOException("The previous version changed while it was in Trash")
            }
            back
        }
        DerivedData(context).dropDigitalDerivedCaches(id)
        restored
    }

    // ------------------------------------------------------------------ extract / split / merge

    /** Extracts pages into a fresh PDF graph; omitted pages contribute no objects or resources. */
    suspend fun extract(id: String, pageIds: List<String>, name: String?): ScanDocument =
        withContext(Dispatchers.IO) {
            requirePagesEnabled()
            val doc = editableDocument(id)
            val draft = draftFor(doc)
            val wanted = pageIds.toSet()
            if (wanted.isEmpty()) throw IOException("Choose at least one page")
            if (!wanted.all { draft.page(it) != null }) throw IOException("No such page")
            val selected = draft.entries.filter { it.id in wanted }
            val positions = selected.map { draft.entries.indexOf(it) }
            val fallback = when {
                positions.isEmpty() -> doc.name
                positions.size == 1 -> repo.extractedName(doc.name, positions)
                positions.last() - positions.first() == positions.size - 1 ->
                    repo.extractedName(doc.name, positions)
                else -> OutputNames.uniqueName(
                    doc.name + " (pages " + positions.joinToString(", ") { (it + 1).toString() } + ")",
                    repo.listDocuments(true).map { it.name }
                )
            }
            val outName = cleanName(name) ?: fallback
            buildAndPublish(doc, draft, selected, outName, discard = false)
        }

    /**
     * Splits the displayed page list into fresh digital documents. Ranges are 0-based over the
     * current draft order; every page must appear exactly once and no range may be empty.
     */
    suspend fun split(id: String, ranges: List<IntRange>, name: String?): List<ScanDocument> =
        withContext(Dispatchers.IO) {
            requirePagesEnabled()
            if (ranges.isEmpty() || ranges.size > MAX_SPLIT_PARTS) throw IOException("Choose the parts to save")
            val doc = editableDocument(id)
            val draft = draftFor(doc)
            val seen = IntArray(draft.entries.size)
            val parts = ranges.map { range ->
                if (range.isEmpty()) throw IOException("A part has no pages")
                if (range.first < 0 || range.last >= draft.entries.size) throw IOException("No such page")
                val entries = range.map { index ->
                    seen[index]++
                    draft.entries[index]
                }
                entries
            }
            if (seen.any { it != 1 }) throw IOException("Every page must be in exactly one part")
            val base = cleanName(name) ?: doc.name
            val existing = repo.listDocuments(true).map { it.name }.toMutableList()
            val names = parts.mapIndexed { index, _ ->
                OutputNames.forSplitPart(base, index + 1, existing, partWord = "part").also { existing += it }
            }
            splitGroup(doc, parts, names)
        }

    /**
     * Merges digital and raster documents. Digital pages keep their graph and text; raster pages
     * become image pages in the same PDF, with their existing OCR text layer when there is one.
     */
    suspend fun merge(sourceIds: List<String>, name: String?): ScanDocument =
        withContext(Dispatchers.IO) {
            requirePagesEnabled()
            if (sourceIds.size < 2) throw IOException("Pick at least two documents")
            val sources = sourceIds.map { id ->
                val doc = repo.getDocument(id) ?: throw IOException("Document not found")
                guard(doc)
                doc
            }
            val outName = cleanName(name) ?: OutputNames.forTool(
                sources.first().name, "Merged", repo.listDocuments(true).map { it.name }
            )
            val work = workDir("merge")
            try {
                val kinds = ArrayList<PageKind>()
                val handles = ArrayList<DigitalPdfHandle>()
                repo.openDigitalEngine().use { engine ->
                    try {
                        for (source in sources) {
                            if (source.contentKind == ContentKind.DIGITAL) {
                                handles += engine.open(source.pdfFile)
                                repeat(source.pageCount) { kinds += PageKind.DIGITAL }
                            } else {
                                if (source.pageFiles.isEmpty()) throw IOException("A document has no pages")
                                val imagePdf = File(work, "raster-${handles.size}.pdf")
                                val geo = repo.ocrStore.readGeo(source.id)
                                val layers = source.pageFiles.mapIndexedNotNull { index, file ->
                                    geo[file.name]?.let { index to it }
                                }.toMap()
                                PdfGenerator.imagesToPdf(
                                    source.pageFiles, imagePdf,
                                    textLayers = layers,
                                    pageSizes = List(source.pageFiles.size) { null }
                                )
                                handles += engine.open(imagePdf)
                                repeat(source.pageFiles.size) { kinds += PageKind.IMAGE }
                            }
                        }
                        val merged = File(work, "merged.pdf")
                        engine.merge(handles, merged)
                        val info = engine.open(merged).use { engine.inspectPages(it) }
                        if (info.size != kinds.size) throw IOException("The merge lost pages")
                        val ids = kinds.map { UUID.randomUUID().toString() }
                        publishVerified(engine, merged, outName, ids, kinds)
                    } finally {
                        handles.forEach { runCatching { it.close() } }
                    }
                }
            } finally {
                DigitalStorage.deleteOwnedTree(work)
            }
        }

    // ------------------------------------------------------------------ group publish

    private fun splitGroup(
        doc: ScanDocument,
        parts: List<List<Page>>,
        names: List<String>
    ): List<ScanDocument> {
        val token = UUID.randomUUID().toString()
        val stagingRoot = storage.root(DigitalStorage.STAGING)
        val group = File(stagingRoot, "$GROUP_PREFIX$token")
        if (group.exists() || !group.mkdir()) throw IOException("Not enough storage for this split")
        val journal = File(group, GROUP_JOURNAL)
        val memberIds = parts.map { UUID.randomUUID().toString() }
        val generations = parts.map { UUID.randomUUID().toString() }
        val hashes = HashMap<String, String>()
        var sealed = false
        try {
            writeGroupJournal(journal, token, doc.id, "building", memberIds, generations, parts.map { it.size }, names, null)
            OpFaults.at("digital:group:building")
            val work = workDir("split")
            try {
                repo.openDigitalEngine().use { engine ->
                    parts.forEachIndexed { index, entries ->
                        val partPdf = File(work, "part-$index.pdf")
                        buildGraph(engine, doc, entries, partPdf)
                        val member = File(group, memberIds[index])
                        if (!member.mkdir()) throw IOException("Not enough storage for this split")
                        storage.writeVerified(
                            member, partPdf, names[index], generations[index], repo::copyDigitalStagePdf,
                            verify = { pdf -> verifyGraph(engine, pdf, entries) }
                        )
                        Durable.syncDir(member)
                        OpFaults.at("digital:group:part:$index")
                    }
                }
            } finally {
                DigitalStorage.deleteOwnedTree(work)
            }
            val identities = memberIds.mapIndexed { index, id ->
                DigitalStorage.identity(File(group, id)) ?: throw IOException("A split part did not verify")
            }
            memberIds.forEachIndexed { index, id -> hashes[id] = identities[index].hash }
            val pageCounts = memberIds.indices.map { index ->
                DigitalStorage.read(File(group, memberIds[index]))?.pageCount
                    ?: throw IOException("A split part did not verify")
            }
            writeGroupJournal(journal, token, doc.id, "sealed", memberIds, generations, pageCounts, names, identities)
            OpFaults.at("digital:group:sealed")
            sealed = true
            val published = repo.withDigitalWriter {
                val liveRoot = storage.root(DigitalStorage.LIVE)
                memberIds.forEachIndexed { index, outId ->
                    val member = File(group, outId)
                    if (DigitalStorage.identity(member) != identities[index] || DigitalStorage.read(member) == null) {
                        throw IOException("A split part changed before it was saved")
                    }
                    if (repo.digitalIdReserved(outId, ignoreStage = true)) throw IOException("A document id is reserved")
                    val live = File(liveRoot, outId)
                    if (live.exists()) throw IOException("A document id is reserved")
                    repo.resolveNameBeforePublish(member)
                    OpFaults.at("digital:group:before_rename:$index")
                    ensureNotInterrupted()
                    if (!member.renameTo(live)) throw IOException("Could not save split part ${index + 1}")
                    Durable.syncDir(liveRoot)
                    Durable.syncDir(group)
                    OpFaults.at("digital:group:renamed:$index")
                }
                memberIds.map { id ->
                    val live = File(liveRoot, id)
                    DigitalStorage.read(live) ?: DigitalStorage.verify(live)
                        ?: throw IOException("A saved split part is unavailable")
                }
            }
            journal.delete()
            Durable.syncDir(group)
            DigitalStorage.deleteOwnedTree(group)
            Durable.syncDir(stagingRoot)
            OpFaults.at("digital:group:published")
            return published
        } catch (e: Exception) {
            if (!sealed) {
                DigitalStorage.deleteOwnedTree(group)
                Durable.syncDir(stagingRoot)
            } else {
                // A non-fatal failure after the first rename (e.g. ENOSPC) is rolled back now.
                // A process death is an Error and skips this: the sealed journal lets startup
                // recovery complete the whole group instead.
                runCatching { rollbackGroup(group, memberIds, hashes) }
            }
            throw e
        }
    }

    private fun writeGroupJournal(
        journal: File,
        token: String,
        sourceId: String,
        state: String,
        ids: List<String>,
        generations: List<String>,
        pageCounts: List<Int>,
        names: List<String>,
        identities: List<DigitalStorage.Identity>?
    ) {
        val text = buildString {
            appendLine(GROUP_HEADER)
            appendLine("token=$token")
            appendLine("source=$sourceId")
            appendLine("state=$state")
            appendLine("count=${ids.size}")
            ids.indices.forEach { index ->
                append("m=").append(ids[index]).append('\t').append(generations[index])
                if (identities != null) {
                    val identity = identities[index]
                    append('\t').append(identity.hash).append('\t').append(identity.manifestHash)
                        .append('\t').append(pageCounts[index])
                } else {
                    append("\t-\t-\t").append(pageCounts[index])
                }
                append('\t').append(names[index]).append('\n')
            }
        }
        if (text.toByteArray(Charsets.UTF_8).size > MAX_JOURNAL_BYTES) throw IOException("The split is too large")
        Durable.atomicWriteText(journal, text)
        Durable.syncDir(journal.parentFile!!)
    }

    // ------------------------------------------------------------------ engine graph

    /**
     * Builds the selected page list as one fresh PDF. Digital pages are copied as pages (text,
     * vectors and crop boxes retained); an inserted photo becomes one image page. Rotations are
     * applied to the output page, so the crop box and page identity stay unchanged.
     */
    private fun buildGraph(engine: DigitalPdfEngine, doc: ScanDocument, entries: List<Page>, out: File) {
        if (entries.isEmpty()) throw IOException("Choose at least one page")
        val work = workDir("graph")
        val handles = ArrayList<DigitalPdfHandle>()
        try {
            val base = engine.open(doc.pdfFile)
            try {
                var run = ArrayList<Int>()
                fun flush() {
                    if (run.isEmpty()) return
                    handles += engine.copyPages(base, run.toIntArray(), File(work, "run-${handles.size}.pdf"))
                    run = ArrayList()
                }
                entries.forEach { entry ->
                    val source = entry.sourceIndex
                    if (source == null) {
                        flush()
                        val photo = drafts().fileOf(doc.id, requireNotNull(entry.image))
                        if (!photo.isFile) throw IOException("An inserted photo is missing")
                        val image = File(work, "photo-${handles.size}.pdf")
                        PdfGenerator.imagesToPdf(
                            listOf(photo), image,
                            pageSizes = listOf(entry.mediaBox.width().toInt() to entry.mediaBox.height().toInt())
                        )
                        handles += engine.open(image)
                    } else {
                        run += source
                    }
                }
                flush()
            } finally {
                base.close()
            }
            if (handles.isEmpty()) throw IOException("Choose at least one page")
            val assembled = if (handles.size == 1) {
                handles.removeAt(0)
            } else {
                val merged = File(work, "assembled.pdf")
                engine.merge(handles, merged)
                handles.forEach { runCatching { it.close() } }
                handles.clear()
                engine.open(merged)
            }
            try {
                val editable = engine.beginEdit(assembled)
                try {
                    val current = engine.inspectPages(editable)
                    if (current.size != entries.size) throw IOException("The page graph lost pages")
                    entries.forEachIndexed { index, entry ->
                        if (current[index].rotation != entry.rotation) {
                            engine.rotate(editable, index, entry.rotation)
                        }
                    }
                    engine.saveFull(editable, out)
                } finally {
                    editable.close()
                }
            } finally {
                assembled.close()
            }
        } finally {
            handles.forEach { runCatching { it.close() } }
            DigitalStorage.deleteOwnedTree(work)
        }
    }

    private fun verifyGraph(engine: DigitalPdfEngine, pdf: File, entries: List<Page>): List<PageRef> {
        val info = engine.open(pdf).use { engine.inspectPages(it) }
        if (info.size != entries.size) throw IOException("The saved page count changed")
        return entries.mapIndexed { index, entry ->
            val page = info[index]
            PageRef(
                entry.id, index, page.mediaBox.toBox(), page.cropBox.toBox(), page.rotation, entry.kind
            )
        }
    }

    private fun publishVerified(
        engine: DigitalPdfEngine,
        pdf: File,
        name: String,
        ids: List<String>,
        kinds: List<PageKind>
    ): ScanDocument {
        val entries = ids.mapIndexed { index, id -> Page(id, 0, null, 0, PageBox(0.0, 0.0, 1.0, 1.0), PageBox(0.0, 0.0, 1.0, 1.0), kinds[index]) }
        return repo.digitalTransaction.publish(pdf, name, UUID.randomUUID().toString(), { file ->
            val info = engine.open(file).use { engine.inspectPages(it) }
            if (info.size != entries.size) throw IOException("The saved page count changed")
            entries.mapIndexed { index, entry ->
                val page = info[index]
                PageRef(entry.id, index, page.mediaBox.toBox(), page.cropBox.toBox(), page.rotation, entry.kind)
            }
        })
    }

    private fun buildAndPublish(
        doc: ScanDocument,
        draft: Draft,
        entries: List<Page>,
        name: String,
        discard: Boolean
    ): ScanDocument {
        val work = workDir("save")
        try {
            val out = File(work, "draft.pdf")
            val published = repo.openDigitalEngine().use { engine ->
                buildGraph(engine, doc, entries, out)
                repo.digitalTransaction.publish(out, name, UUID.randomUUID().toString(), { file ->
                    verifyGraph(engine, file, entries)
                })
            }
            if (discard) synchronized(DigitalDraftStore.LOCK) { drafts().discard(doc.id) }
            return published
        } finally {
            DigitalStorage.deleteOwnedTree(work)
        }
    }

    // ------------------------------------------------------------------ recovery

    /**
     * Finishes or rolls back a crashed split group and a crashed Replace. Runs on the startup
     * recovery worker. Verification is storage-level (hash/inode), never an engine parse, so a
     * corrupt PDF cannot make startup bind the PDF engine.
     */
    fun recover(): Int {
        var finished = 0
        synchronized(DigitalDraftStore.LOCK) { drafts().removeDiscardLeftovers() }
        val stagingRoot = storage.existingRoot(DigitalStorage.STAGING)
        if (DigitalStorage.owned(stagingRoot) && stagingRoot.isDirectory) {
            // Scratch from a killed merge/save/graph/split build. No journal, no authority:
            // these folders only ever held private intermediate PDFs/JPEGs.
            stagingRoot.listFiles { f ->
                f.isDirectory && !f.name.startsWith(GROUP_PREFIX) &&
                    WORK_PREFIXES.any { f.name.startsWith(it) }
            }.orEmpty().forEach { work ->
                if (DigitalStorage.owned(work)) DigitalStorage.deleteOwnedTree(work)
            }
            stagingRoot.listFiles { f -> f.isDirectory && f.name.startsWith(GROUP_PREFIX) }
                .orEmpty().forEach { group ->
                    try { if (recoverGroup(group)) finished++ } catch (_: IOException) { /* retain */ }
                }
            stagingRoot.listFiles { f -> f.isDirectory && f.name.startsWith(REPLACE_PREFIX) }
                .orEmpty().forEach { stage ->
                    try { if (recoverReplace(stage)) finished++ } catch (_: IOException) { /* retain */ }
                }
        }
        return finished
    }

    private fun recoverGroup(group: File): Boolean {
        if (!DigitalStorage.owned(group) || !group.isDirectory) return false
        val journal = File(group, GROUP_JOURNAL)
        if (!journal.isFile) {
            // A group only becomes visible after its sealed journal exists; nothing was renamed.
            return DigitalStorage.deleteOwnedTree(group)
        }
        val lines = DigitalStorage.boundedLines(journal, MAX_JOURNAL_BYTES)
        if (lines.firstOrNull() != GROUP_HEADER) return false
        val fields = lines.drop(1).associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val token = fields["token"]?.takeIf { DigitalStorage.token(it) } ?: return false
        if (group.name != GROUP_PREFIX + token) return false
        val state = fields["state"] ?: return false
        val ids = ArrayList<String>()
        val hashes = HashMap<String, String>()
        val generations = HashMap<String, String>()
        val names = HashMap<String, String>()
        val pageCounts = HashMap<String, Int>()
        for (line in lines) {
            if (!line.startsWith("m=")) continue
            val a = line.removePrefix("m=").split('\t')
            if (a.size != 6 || !DigitalStorage.safeId(a[0]) || !DigitalStorage.token(a[1])) return false
            ids += a[0]
            generations[a[0]] = a[1]
            val pages = a[4].toIntOrNull()?.takeIf { it in 1..DigitalStorage.MAX_PAGES } ?: return false
            pageCounts[a[0]] = pages
            if (a[2] == "-") {
                if (state == "sealed") return false
            } else {
                if (!HASH.matches(a[2]) || !HASH.matches(a[3])) return false
                hashes[a[0]] = a[2]
            }
            if (a[5].isBlank() || a[5].length > 512) return false
            names[a[0]] = a[5]
        }
        if (ids.isEmpty() || ids.size != fields["count"]?.toIntOrNull()) return false
        if (state == "building") {
            return DigitalStorage.deleteOwnedTree(group)
        }
        if (state != "sealed") return false
        val liveRoot = storage.root(DigitalStorage.LIVE)
        data class Member(val id: String, val live: File, val staged: File, val liveReady: Boolean, val stagedReady: Boolean)
        val members = ids.map { id ->
            val live = File(liveRoot, id)
            val staged = File(group, id)
            val liveDoc = if (live.isDirectory) DigitalStorage.verify(live) else null
            val stagedDoc = if (staged.isDirectory) DigitalStorage.verify(staged) else null
            Member(
                id, live, staged,
                liveReady = liveDoc?.contentGeneration == generations[id] &&
                    liveDoc?.contentSha256 == hashes[id] && liveDoc?.pageCount == pageCounts[id],
                stagedReady = stagedDoc?.contentGeneration == generations[id] &&
                    stagedDoc?.contentSha256 == hashes[id] && stagedDoc?.pageCount == pageCounts[id]
            )
        }
        if (members.all { it.liveReady && !it.staged.exists() }) {
            journal.delete()
            DigitalStorage.deleteOwnedTree(group)
            Durable.syncDir(liveRoot)
            return true
        }
        if (members.any { !it.stagedReady && !it.liveReady }) {
            // One part is gone or altered: this group can never complete. Remove only the
            // exact outputs this group created; a user-modified document is left alone.
            return rollbackGroup(group, members.map { it.id }, hashes)
        }
        return repo.withDigitalWriter {
            for (member in members) {
                if (member.liveReady) continue
                if (!member.stagedReady) continue
                if (repo.digitalIdReserved(member.id, ignoreStage = true) || member.live.exists()) {
                    return@withDigitalWriter rollbackGroup(group, members.map { it.id }, hashes)
                }
                repo.resolveNameBeforePublish(member.staged)
                if (!member.staged.renameTo(member.live)) {
                    return@withDigitalWriter rollbackGroup(group, members.map { it.id }, hashes)
                }
                Durable.syncDir(liveRoot)
                Durable.syncDir(group)
            }
            journal.delete()
            DigitalStorage.deleteOwnedTree(group)
            Durable.syncDir(liveRoot)
            true
        }
    }

    private fun rollbackGroup(group: File, ids: List<String>, hashes: Map<String, String>): Boolean {
        val liveRoot = storage.root(DigitalStorage.LIVE)
        var complete = true
        repo.withDigitalWriter {
            for (id in ids) {
                val live = File(liveRoot, id)
                if (!live.isDirectory) continue
                val doc = DigitalStorage.verify(live) ?: continue
                if (doc.contentSha256 != hashes[id]) continue // user work: never delete
                if (!DigitalStorage.deleteOwnedTree(live)) complete = false
                Durable.syncDir(liveRoot)
            }
        }
        if (!complete) return false
        File(group, GROUP_JOURNAL).delete()
        DigitalStorage.deleteOwnedTree(group)
        Durable.syncDir(storage.existingRoot(DigitalStorage.STAGING))
        return true
    }

    private fun recoverReplace(stage: File): Boolean {
        val marker = File(stage, REPLACE_MARKER)
        if (!marker.isFile) {
            // Unmarked staging from a Replace that never validated: not authority.
            return DigitalStorage.deleteOwnedTree(stage)
        }
        val lines = DigitalStorage.boundedLines(marker, 4096)
        if (lines.firstOrNull() != REPLACE_HEADER) return false
        val fields = lines.drop(1).associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val id = fields["document"]?.takeIf { DigitalStorage.safeId(it) } ?: return false
        val token = fields["token"]?.takeIf { DigitalStorage.token(it) } ?: return false
        if (stage.name != REPLACE_PREFIX + token) return false
        val oldGeneration = fields["old_generation"]?.takeIf { DigitalStorage.token(it) } ?: return false
        val newGeneration = fields["new_generation"]?.takeIf { DigitalStorage.token(it) } ?: return false
        val newSha = fields["new_sha"] ?: return false
        val liveRoot = storage.root(DigitalStorage.LIVE)
        val live = File(liveRoot, id)
        val liveDoc = if (live.isDirectory) DigitalStorage.verify(live) else null
        val stageDoc = DigitalStorage.verify(stage)
        if (liveDoc != null) {
            if (liveDoc.contentGeneration == newGeneration && liveDoc.contentSha256 == newSha) {
                marker.delete()
                DigitalStorage.deleteOwnedTree(stage)
                Durable.syncDir(liveRoot)
                return true
            }
            // The live document is still authority: this Replace never committed. The stage was
            // never visible and is not a revision of anything.
            DigitalStorage.deleteOwnedTree(stage)
            Durable.syncDir(liveRoot)
            return true
        }
        if (stageDoc != null && stageDoc.contentGeneration == newGeneration && stageDoc.contentSha256 == newSha) {
            val previous = repo.listTrash().firstOrNull {
                it.document.contentKind == ContentKind.DIGITAL && it.originalId == id && it.previousToken == token
            }
            if (previous != null) {
                repo.withDigitalWriter {
                    if (live.exists() || !stage.renameTo(live)) throw IOException("Could not finish the save")
                    Durable.syncDir(liveRoot)
                    Durable.syncDir(stage.parentFile!!)
                    marker.delete()
                }
                Durable.syncDir(liveRoot)
                return true
            }
        }
        // The new revision cannot be completed. If the old one was already moved to Trash, put
        // it back rather than leaving the user with no document at that id.
        val previous = repo.listTrash().firstOrNull {
            it.document.contentKind == ContentKind.DIGITAL && it.originalId == id && it.previousToken == token
        } ?: return false
        if (previous.document.contentGeneration != oldGeneration) return false
        repo.withDigitalWriter {
            if (live.exists()) throw IOException("The document id is in use")
            repo.restoreFromTrash(previous.key)
            DigitalStorage.deleteOwnedTree(stage)
            Durable.syncDir(liveRoot)
        }
        return true
    }

    // ------------------------------------------------------------------ helpers

    private fun edit(id: String, expectedRevision: Long, transform: (Draft) -> Draft): Draft {
        requirePagesEnabled()
        val doc = editableDocument(id)
        return synchronized(DigitalDraftStore.LOCK) { editLocked(doc, expectedRevision, transform) }
    }

    private fun editLocked(doc: ScanDocument, expectedRevision: Long, transform: (Draft) -> Draft): Draft {
        val store = drafts()
        val current = store.load(doc.id) ?: throw DigitalDraftStore.DigitalDraftStale("There is no page draft")
        if (!current.matches(doc)) throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
        return store.update(doc, expectedRevision, transform)
    }

    private fun checkedDraft(id: String, expectedRevision: Long, doc: ScanDocument): Draft {
        val draft = synchronized(DigitalDraftStore.LOCK) {
            drafts().load(id) ?: throw DigitalDraftStore.DigitalDraftStale("There is no page draft")
        }
        if (!draft.matches(doc)) throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
        if (draft.revision != expectedRevision) {
            throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_REVISION)
        }
        return draft
    }

    /** The draft if the user started one, else the live page manifest without writing. */
    private fun draftFor(doc: ScanDocument): Draft {
        val existing = synchronized(DigitalDraftStore.LOCK) { drafts().load(doc.id) }
        if (existing != null) {
            if (!existing.matches(doc)) throw DigitalDraftStore.DigitalDraftStale(DigitalDraftStore.STALE_BASE)
            return existing
        }
        val now = System.currentTimeMillis()
        return Draft(
            doc.id, requireNotNull(doc.contentGeneration), requireNotNull(doc.contentSha256), doc.pageCount,
            now, now, 0, 0, 1,
            doc.pageRefs.map { Page(it.id, it.index, null, it.rotation, it.mediaBox, it.cropBox, it.kind) },
            emptySet(), emptyList()
        )
    }

    private fun editableDocument(id: String): ScanDocument {
        val dir = liveDir(id) ?: throw IOException("Document not found")
        val doc = DigitalStorage.read(dir) ?: DigitalStorage.verify(dir) ?: throw IOException("Document unavailable")
        guard(doc)
        if (doc.contentKind != ContentKind.DIGITAL) throw IOException("This is not a digital PDF")
        return doc
    }

    private fun guard(doc: ScanDocument) {
        if (doc.isLocked || File(doc.pdfFile.parentFile, PdfProtection.LOCK_FILE).exists()) {
            throw PdfProtection.DocumentLocked("This document is locked")
        }
        if (doc.isVaulted || File(doc.pdfFile.parentFile, "vault.flag").exists()) {
            throw IOException("This document is in the Vault")
        }
    }

    private fun liveDir(id: String): File? {
        if (!DigitalStorage.safeId(id)) return null
        val root = storage.existingRoot(DigitalStorage.LIVE)
        val dir = File(root, id)
        return dir.takeIf {
            DigitalStorage.owned(root) && DigitalStorage.owned(it) &&
                DigitalStorage.isDirectChild(root, it) && it.isDirectory
        }
    }

    private fun requirePagesEnabled() {
        if (!storage.writesEnabled()) throw IOException("Digital page editing is not enabled")
        val flags = context.getSharedPreferences("digital_capabilities", Context.MODE_PRIVATE)
        if (!flags.getBoolean("digital_pages", false)) {
            throw IOException("Digital page editing is not enabled")
        }
    }

    private fun workDir(label: String): File {
        val root = storage.root(DigitalStorage.STAGING)
        val dir = File(root, ".$label-${UUID.randomUUID()}")
        if (!dir.mkdir()) throw IOException("Not enough storage for this operation")
        return dir
    }

    private fun cleanName(name: String?): String? =
        name?.trim()?.replace('\n', ' ')?.replace('\t', ' ')?.takeIf { it.isNotBlank() && it.length <= 512 }

    /** The last cancellation check before a user-visible rename; the engine has its own. */
    private fun ensureNotInterrupted() {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Cancelled")
    }

    private fun com.scanwhirl.app.pdf.engine.PdfRect.toBox() = PageBox(
        x.toDouble(), y.toDouble(), (x + width).toDouble(), (y + height).toDouble()
    )

    private fun PageBox.width() = right - left
    private fun PageBox.height() = top - bottom

    private companion object {
        const val GROUP_PREFIX = ".group-"
        const val REPLACE_PREFIX = ".replace-"
        const val GROUP_JOURNAL = ".group.txt"
        const val REPLACE_MARKER = ".replace"
        const val GROUP_HEADER = "scanwhirl-digital-group-v1"
        const val REPLACE_HEADER = "scanwhirl-digital-replace-v1"
        const val MAX_JOURNAL_BYTES = 1024L * 1024
        const val MAX_SPLIT_PARTS = 100
        val WORK_PREFIXES = listOf(".merge-", ".split-", ".graph-", ".save-")
        val HASH = Regex("^[0-9a-f]{64}$")
    }
}
