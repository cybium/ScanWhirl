package com.scanwhirl.app.store

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.pdfengine.DigitalPdfGate
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDDocumentInformation
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.action.PDActionURI
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/**
 * W7b-4: the eight §5 proofs for digital page editing. Every output is re-opened with Apache
 * PDFBox 3.0.8, an independent reader that never ships in the APK; the pages manifest kept in the
 * app is never used as the oracle. All PDFs and names are fictional.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DigitalPagesTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var pages: DigitalPages
    private lateinit var root: File
    private val flags get() = app.getSharedPreferences("digital_capabilities", Context.MODE_PRIVATE)
    private val roots = listOf(
        DigitalStorage.LIVE, DigitalStorage.TRASH, DigitalStorage.ESCROW,
        DigitalStorage.STAGING, DigitalStorage.DRAFTS, "documents", "trash", "drafts", "import_discard"
    )
    private var engineSeq = 0

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        pages = DigitalPages(repo)
        root = File(app.cacheDir, "w7b4-${System.nanoTime()}").apply { mkdirs() }
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        flags.edit().clear().commit()
        flags.edit().putBoolean("digital_store_read", true)
            .putBoolean("digital_import", true).putBoolean("digital_pages", true).commit()
        ScanRepository.usableSpace = { Long.MAX_VALUE }
        ScanRepository.digitalEngineFactory = { ctx ->
            PdfBoxDigitalEngine(
                ctx, DigitalPdfGate(),
                File(root, "engine-${engineSeq++}"), enforceWorkerThread = false
            )
        }
    }

    @After
    fun tearDown() {
        OpFaults.reset()
        DigitalStorage.verificationProbe = null
        DigitalStorage.clearVerificationCacheForTests()
        ScanRepository.resetTestSeams()
        root.deleteRecursively()
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        flags.edit().clear().commit()
    }

    private fun <T> io(block: suspend () -> T): T = kotlinx.coroutines.runBlocking { block() }

    // ---------------------------------------------------------------- fixtures

    /** A classic-xref digital fixture with one unique selectable line per page. */
    private fun makePdf(
        name: String,
        pages: Int,
        marker: String,
        croppedPage: Int? = null,
        secret: String? = null,
        outlineSecret: Boolean = false
    ): File {
        val file = File(root, name)
        PDDocument().use { doc ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle(612f, 792f))
                doc.addPage(page)
                if (index == croppedPage) page.cropBox = PDRectangle(10f, 20f, 290f, 380f)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("$marker page ${index + 1}")
                    cs.endText()
                    if (secret != null && index == 1) {
                        cs.beginText()
                        cs.setFont(PDType1Font.HELVETICA, 12f)
                        cs.newLineAtOffset(50f, 660f)
                        cs.showText(secret)
                        cs.endText()
                    }
                }
                if (secret != null && index == 1) {
                    page.annotations = listOf(PDAnnotationLink().apply {
                        rectangle = PDRectangle(50f, 640f, 300f, 18f)
                        action = PDActionURI().apply { uri = "https://example.invalid/$secret" }
                    })
                }
            }
            if (secret != null) {
                doc.documentInformation = PDDocumentInformation().apply {
                    title = "Private $secret"
                    subject = secret
                }
            }
            if (outlineSecret && secret != null) {
                val outline = PDDocumentOutline()
                outline.addLast(PDOutlineItem().apply {
                    title = "Chapter $secret"
                    setDestination(doc.getPage(1))
                })
                doc.documentCatalog.documentOutline = outline
            }
            doc.save(file)
        }
        return file
    }

    private fun refs(engine: PdfBoxDigitalEngine, pdf: File): List<PageRef> =
        engine.open(pdf).use { handle ->
            engine.inspectPages(handle).map { page ->
                PageRef(
                    UUID.randomUUID().toString(), page.index,
                    com.scanwhirl.app.model.PageBox(
                        page.mediaBox.x.toDouble(), page.mediaBox.y.toDouble(),
                        (page.mediaBox.x + page.mediaBox.width).toDouble(),
                        (page.mediaBox.y + page.mediaBox.height).toDouble()
                    ),
                    com.scanwhirl.app.model.PageBox(
                        page.cropBox.x.toDouble(), page.cropBox.y.toDouble(),
                        (page.cropBox.x + page.cropBox.width).toDouble(),
                        (page.cropBox.y + page.cropBox.height).toDouble()
                    ),
                    page.rotation, com.scanwhirl.app.model.PageKind.DIGITAL
                )
            }
        }

    private fun publish(pdf: File, name: String = "Fictional form"): String {
        val id = UUID.randomUUID().toString()
        PdfBoxDigitalEngine(app, DigitalPdfGate(), File(root, "publish-engine"), enforceWorkerThread = false).use { engine ->
            repo.digitalTransaction.publish(pdf, name, id, { staged -> refs(engine, staged) })
        }
        return id
    }

    private fun oraclePages(pdf: File): List<String> = Loader.loadPDF(pdf).use { doc ->
        (0 until doc.numberOfPages).map { index ->
            PDFTextStripper().apply {
                startPage = index + 1
                endPage = index + 1
            }.getText(doc)
        }
    }

    private fun raw(pdf: File): String = pdf.readBytes().toString(Charsets.ISO_8859_1)

    private fun photo(name: String = "photo.jpg"): File {
        val bitmap = android.graphics.Bitmap.createBitmap(600, 800, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawRect(20f, 20f, 300f, 400f, android.graphics.Paint().apply {
            color = android.graphics.Color.rgb(40, 90, 160)
        })
        val file = File(root, name)
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
        bitmap.recycle()
        return file
    }

    private fun assertNoStaging() {
        assertTrue(
            "digital staging must be empty: " +
                DigitalStorage(app).dirs(DigitalStorage.STAGING).map { it.name },
            DigitalStorage(app).dirs(DigitalStorage.STAGING).isEmpty()
        )
    }

    // ---------------------------------------------------------------- §5 named proofs

    @Test
    fun DragKeepsIdentityAndText() {
        val id = publish(makePdf("drag.pdf", 3, "DRAG"))
        val before = repo.getDocument(id)!!
        val originalBytes = before.pdfFile.readBytes()
        val draft = io { pages.draft(id) }
        val ids = draft.pageIds
        assertEquals(3, ids.size)

        val reordered = io { pages.reorder(id, draft.revision, listOf(ids[2], ids[0], ids[1])) }
        assertEquals(listOf(ids[2], ids[0], ids[1]), reordered.pageIds)
        assertEquals("a drag writes no PDF", originalBytes.size.toLong(), before.pdfFile.length())
        assertArrayEquals(originalBytes, before.pdfFile.readBytes())

        val saved = io { pages.saveCopy(id, reordered.revision, "Drag copy") }
        assertEquals(ContentKind.DIGITAL, saved.contentKind)
        assertEquals("page lineage follows the drag", listOf(ids[2], ids[0], ids[1]), saved.pageRefs.map { it.id })
        val text = oraclePages(saved.pdfFile)
        assertEquals(3, text.size)
        assertTrue(text[0].contains("DRAG page 3"))
        assertTrue(text[1].contains("DRAG page 1"))
        assertTrue(text[2].contains("DRAG page 2"))
        assertArrayEquals("the source is untouched", originalBytes, before.pdfFile.readBytes())
    }

    @Test
    fun RotateKeepsCropAndSelection() {
        val id = publish(makePdf("rotate.pdf", 2, "ROTATE", croppedPage = 0))
        val draft = io { pages.draft(id) }
        val first = draft.entries.first()
        assertEquals(10.0, first.cropBox.left, 0.01)
        assertEquals(20.0, first.cropBox.bottom, 0.01)
        assertEquals(300.0, first.cropBox.right, 0.01)
        assertEquals(400.0, first.cropBox.top, 0.01)

        val selected = io { pages.select(id, draft.revision, setOf(first.id)) }
        val rotated = io { pages.rotate(id, selected.revision, first.id, 90) }
        val page = rotated.page(first.id)!!
        assertEquals(90, page.rotation)
        assertEquals("rotation keeps the crop box", first.cropBox, page.cropBox)
        assertEquals("rotation keeps the selection", setOf(first.id), rotated.selection)

        val saved = io { pages.saveCopy(id, rotated.revision, "Rotate copy") }
        val ref = saved.pageRefs.first { it.id == first.id }
        assertEquals(90, ref.rotation)
        assertEquals(10.0, ref.cropBox.left, 0.01)
        assertEquals(20.0, ref.cropBox.bottom, 0.01)
        assertEquals(300.0, ref.cropBox.right, 0.01)
        assertEquals(400.0, ref.cropBox.top, 0.01)
        Loader.loadPDF(saved.pdfFile).use { doc ->
            assertEquals(90, doc.getPage(0).rotation)
            assertEquals(10f, doc.getPage(0).cropBox.lowerLeftX, 0.01f)
            assertEquals(400f, doc.getPage(0).cropBox.upperRightY, 0.01f)
        }
        // Text order on a rotated page is reader-specific (the W7b-1 rotation proof is structural);
        // the unrotated neighbour proves the save kept selectable text.
        val text = oraclePages(saved.pdfFile)
        assertEquals(2, text.size)
        assertTrue(text[1].contains("ROTATE page 2"))
    }

    @Test
    fun DeleteKeepsNeighbourTextAndIdentity() {
        val id = publish(makePdf("delete.pdf", 3, "DELETE"))
        val original = repo.getDocument(id)!!
        val originalBytes = original.pdfFile.readBytes()
        val draft = io { pages.draft(id) }
        val ids = draft.pageIds
        val after = io { pages.delete(id, draft.revision, listOf(ids[1])) }
        assertEquals(listOf(ids[0], ids[2]), after.pageIds)
        assertArrayEquals("delete writes no PDF", originalBytes, original.pdfFile.readBytes())
        val saved = io { pages.saveCopy(id, after.revision, "Delete copy") }
        assertEquals(2, saved.pageCount)
        assertEquals(listOf(ids[0], ids[2]), saved.pageRefs.map { it.id })
        val text = oraclePages(saved.pdfFile)
        assertTrue(text[0].contains("DELETE page 1"))
        assertTrue(text[1].contains("DELETE page 3"))
        assertFalse("the deleted page is gone", text.joinToString(" ").contains("DELETE page 2"))
    }

    @Test
    fun InsertPhotoDoesNotFlattenNeighbor() {
        val id = publish(makePdf("insert.pdf", 2, "INSERT"))
        val draft = io { pages.draft(id) }
        val ids = draft.pageIds
        val photo = photo()
        val inserted = io { pages.insertPhoto(id, draft.revision, 1, photo) }
        assertEquals(3, inserted.entries.size)
        val imagePage = inserted.entries[1]
        assertEquals(com.scanwhirl.app.model.PageKind.IMAGE, imagePage.kind)
        assertTrue(imagePage.inserted)

        val saved = io { pages.saveCopy(id, inserted.revision, "Insert copy") }
        assertEquals(3, saved.pageCount)
        assertEquals("the digital pages keep their lineage", ids, listOf(saved.pageRefs[0].id, saved.pageRefs[2].id))
        assertEquals(com.scanwhirl.app.model.PageKind.IMAGE, saved.pageRefs[1].kind)
        val text = oraclePages(saved.pdfFile)
        assertTrue("the page before the photo keeps its digital text", text[0].contains("INSERT page 1"))
        assertTrue("the inserted photo is an image page", text[1].isBlank())
        assertTrue("the page after the photo keeps its digital text", text[2].contains("INSERT page 2"))
        assertFalse("no neighbour was flattened", text[0].isBlank() || text[2].isBlank())
    }

    @Test
    fun ExtractOmitsHiddenResources() {
        val secret = "HIDDEN_SECRET_7B4_19"
        val id = publish(makePdf("extract.pdf", 3, "EXTRACT", secret = secret, outlineSecret = true))
        val draft = io { pages.draft(id) }
        val chosen = listOf(draft.entries[0].id, draft.entries[2].id)
        val extracted = io { pages.extract(id, chosen, "Extract copy") }
        assertEquals(2, extracted.pageCount)
        assertEquals(chosen, extracted.pageRefs.map { it.id })
        val text = oraclePages(extracted.pdfFile)
        assertTrue(text[0].contains("EXTRACT page 1"))
        assertTrue(text[1].contains("EXTRACT page 3"))
        assertFalse("the omitted page's text is gone", text.joinToString(" ").contains("page 2"))
        val bytes = raw(extracted.pdfFile)
        assertFalse("the omitted page's annotation URI is gone", bytes.contains(secret))
        assertFalse("document-level hidden text is gone", bytes.contains(secret))
        assertFalse(bytes.contains("/Outlines"))
        assertFalse(bytes.contains("/Annots"))
        assertFalse(PDDocument.load(extracted.pdfFile).use { it.documentInformation.title ?: "" }.contains(secret))
    }

    @Test
    fun SplitCrashDoesNotPublishHalfGroup() {
        val id = publish(makePdf("split.pdf", 4, "SPLIT"))
        val before = repo.listDocuments().map { it.id }.toSet()
        OpFaults.hook = { step ->
            if (step == "digital:group:before_rename:1") throw SimulatedProcessDeath(step)
        }
        try {
            io { pages.split(id, listOf(0..1, 2..3), "Split copy") }
            fail("the simulated death must escape split")
        } catch (_: SimulatedProcessDeath) {
        } finally {
            OpFaults.reset()
        }

        // A real process death leaves the sealed journal; the next start must finish the group,
        // never expose one of two parts. The library is only read after recovery.
        repo.recoverOperations()
        val after = repo.listDocuments()
        val parts = after.filter { it.id !in before && it.id != id }
        assertEquals("all or nothing: both parts, never one", 2, parts.size)
        assertEquals(listOf(2, 2), parts.map { it.pageCount })
        val texts = parts.flatMap { oraclePages(it.pdfFile) }.joinToString(" ")
        assertTrue(texts.contains("SPLIT page 1") && texts.contains("SPLIT page 4"))
        assertNoStaging()

        // A killed build's private scratch is swept at the next start; it never held authority.
        val stale = File(DigitalStorage(app).root(DigitalStorage.STAGING), ".merge-dead")
        stale.mkdirs()
        File(stale, "half.pdf").writeBytes(byteArrayOf(1, 2, 3))
        repo.recoverOperations()
        assertFalse("orphan merge scratch is swept", stale.exists())

        // The rollback half of the same guarantee: if one staged part is lost, recovery removes
        // the exact part it already published rather than leaving half a split.
        val id2 = publish(makePdf("split2.pdf", 4, "SPLIT2"), "Fictional second form")
        val before2 = repo.listDocuments().map { it.id }.toSet()
        OpFaults.hook = { step ->
            if (step == "digital:group:before_rename:1") throw SimulatedProcessDeath(step)
        }
        try {
            io { pages.split(id2, listOf(0..1, 2..3), "Split2 copy") }
            fail("the simulated death must escape split")
        } catch (_: SimulatedProcessDeath) {
        } finally {
            OpFaults.reset()
        }
        val group = DigitalStorage(app).dirs(DigitalStorage.STAGING).firstOrNull { it.name.startsWith(".group-") }
        assertNotNull("the sealed group journal survives the death", group)
        val staged = group!!.listFiles { f -> f.isDirectory }.orEmpty()
        staged.firstOrNull()?.let { DigitalStorage.deleteOwnedTree(it) }
        repo.recoverOperations()
        val after2 = repo.listDocuments().filter { it.id !in before2 && it.id != id2 }
        assertEquals("a group that cannot complete is rolled back whole", 0, after2.size)
    }

    @Test
    fun ReplaceStaleDraftCannotOverwrite() {
        val id = publish(makePdf("replace.pdf", 2, "REPLACE"))
        val original = repo.getDocument(id)!!
        val draft = io { pages.draft(id) }
        val edited = io { pages.rotate(id, draft.revision, draft.pageIds[0], 90) }
        try {
            io { pages.rotate(id, draft.revision, draft.pageIds[1], 90) }
            fail("an old revision must not overwrite the newer draft")
        } catch (_: DigitalDraftStore.DigitalDraftStale) {
        }
        assertEquals(edited.revision, io { pages.draftOrNull(id) }!!.revision)

        val replaced = io { pages.replace(id, edited.revision, "Replaced form") }
        val currentGeneration = replaced.contentGeneration
        val currentSha = replaced.contentSha256
        assertNotEquals(original.contentGeneration, currentGeneration)

        // The draft object from before the Replace cannot commit over the newer revision.
        try {
            io { pages.replace(id, edited.revision, "Stale form") }
            fail("a stale draft must not overwrite the live revision")
        } catch (_: DigitalDraftStore.DigitalDraftStale) {
        }
        val live = repo.getDocument(id)!!
        assertEquals(currentGeneration, live.contentGeneration)
        assertEquals(currentSha, live.contentSha256)
        assertNoStaging()
    }

    @Test
    fun UndoRestoresExactRevision() {
        val id = publish(makePdf("undo.pdf", 2, "UNDO"))
        val originalBytes = repo.getDocument(id)!!.pdfFile.readBytes()
        val originalGeneration = repo.getDocument(id)!!.contentGeneration
        val originalSha = repo.getDocument(id)!!.contentSha256

        val draft = io { pages.draft(id) }
        val rotated = io { pages.rotate(id, draft.revision, draft.pageIds[0], 90) }
        val undone = io { pages.undo(id, rotated.revision) }
        assertEquals("draft undo restores the exact page list", draft.entries, undone.entries)
        assertEquals("draft undo restores the exact selection", draft.selection, undone.selection)
        assertArrayEquals("draft undo never wrote a PDF", originalBytes, repo.getDocument(id)!!.pdfFile.readBytes())

        val replaced = io { pages.replace(id, undone.revision, "Undo replace") }
        assertNotEquals(originalSha, replaced.contentSha256)
        val restored = io { pages.undoReplace(id) }
        assertEquals("undo restores the exact generation", originalGeneration, restored.contentGeneration)
        assertEquals("undo restores the exact digest", originalSha, restored.contentSha256)
        assertArrayEquals("undo restores the exact bytes", originalBytes, restored.pdfFile.readBytes())
        assertEquals(id, restored.id)
        assertEquals(1, repo.listDocuments().size)
    }

    @Test
    fun MergeKeepsDigitalTextAndAddsRasterImages() {
        val digital = publish(makePdf("merge-digital.pdf", 2, "MERGE"))
        val raster = DocFixtures.saved(repo, app, pages = 1, name = "Fictional scan")
        val digitalBefore = repo.getDocument(digital)!!.pdfFile.readBytes()
        val merged = io { pages.merge(listOf(digital, raster), "Merged copy") }
        assertEquals(3, merged.pageCount)
        assertEquals(
            listOf(com.scanwhirl.app.model.PageKind.DIGITAL, com.scanwhirl.app.model.PageKind.DIGITAL,
                com.scanwhirl.app.model.PageKind.IMAGE),
            merged.pageRefs.map { it.kind }
        )
        val text = oraclePages(merged.pdfFile)
        assertTrue("the digital pages keep their text", text[0].contains("MERGE page 1") && text[1].contains("MERGE page 2"))
        assertTrue("the raster page is an image page", text[2].isBlank())
        assertArrayEquals("the digital source is untouched", digitalBefore, repo.getDocument(digital)!!.pdfFile.readBytes())
    }

    @Test
    fun LockedSelectionNeverExports() {
        val digital = publish(makePdf("locked-digital.pdf", 2, "LOCKED"))
        val digitalDir = repo.getDocument(digital)!!.pdfFile.parentFile!!
        // A draft is made while the document is still editable, then the lock is applied.
        val draft = io { pages.draft(digital) }
        File(digitalDir, PdfProtection.LOCK_FILE).writeText("v1\n")
        assertTrue(repo.getDocument(digital)!!.isLocked)
        val beforeDigital = DigitalStorage(app).dirs(DigitalStorage.LIVE).map { it.name }.toSet()
        try {
            io { pages.extract(digital, listOf(draft.pageIds[0]), "Must not export") }
            fail("a locked digital selection must not export")
        } catch (_: PdfProtection.DocumentLocked) {
        }
        assertEquals(beforeDigital, DigitalStorage(app).dirs(DigitalStorage.LIVE).map { it.name }.toSet())
        assertNoStaging()

        val raster = DocFixtures.saved(repo, app, pages = 2, name = "Fictional raster")
        File(File(repo.docsDir, raster), PdfProtection.LOCK_FILE).writeText("v1\n")
        val beforeRaster = repo.docsDir.listFiles()!!.map { it.name }.toSet()
        try {
            io { repo.extractPages(raster, listOf(0)) }
            fail("a locked raster selection must not export")
        } catch (_: PdfProtection.DocumentLocked) {
        }
        assertEquals(beforeRaster, repo.docsDir.listFiles()!!.map { it.name }.toSet())
        assertTrue(repo.listDocuments().none { it.name == "Must not export" })
    }
}
