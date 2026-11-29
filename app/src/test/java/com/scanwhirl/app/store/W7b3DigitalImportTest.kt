package com.scanwhirl.app.store

import android.app.Application
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.pdfengine.DigitalPdfGate
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/**
 * W7b-3 harm-based proofs. Every PDF is fictional and built here; the real contained
 * engine adapter is used through its test factory (production uses the :pdfengine service).
 * No test may write a real digital document without the explicit capability override.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class W7b3DigitalImportTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private var engines = 0
    private val roots = listOf(
        DigitalStorage.LIVE, DigitalStorage.TRASH, DigitalStorage.ESCROW,
        DigitalStorage.STAGING, DigitalStorage.DRAFTS, "documents", "digital_index_v1"
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        DigitalCapabilities.forceWritesForTests = true
        DigitalEngineProvider.factory = { context ->
            PdfBoxDigitalEngine(
                context,
                DigitalPdfGate(),
                File(context.cacheDir, "w7b3-engine-${engines++}-${System.nanoTime()}"),
                enforceWorkerThread = false
            )
        }
        DigitalPreviews.engineFactory = DigitalEngineProvider.factory
        ScanRepository.usableSpace = { Long.MAX_VALUE }
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        File(app.cacheDir, "digital_import").deleteRecursively()
        File(app.cacheDir, "digital_previews").deleteRecursively()
        repo = ScanRepository(app)
    }

    @After
    fun tearDown() {
        DigitalImport.beforePublish = null
        DigitalEngineProvider.resetForTests()
        DigitalPreviews.engineFactory = null
        DigitalCapabilities.resetForTests()
        ScanRepository.resetTestSeams()
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        Prefs.setAutoCopyToDocuments(app, false)
        AutoExport.save = { context, source, name ->
            com.scanwhirl.app.util.DownloadSaver.savePdfFile(context, source, name)
        }
    }

    // ---------------------------------------------------------------- fixtures

    private fun digitalPdf(pages: Int, marker: String, secretPage: Int? = null): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText(
                        if (secretPage == index + 1) "SECRET-EXCLUDED page ${index + 1}"
                        else "$marker page ${index + 1}"
                    )
                    cs.endText()
                }
            }
            doc.save(out)
        }
        return out.toByteArray()
    }

    /** An interactive PDF: an AcroForm is not eligible for digital editing. */
    private fun javascriptPdf(): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.documentCatalog.acroForm =
                com.tom_roush.pdfbox.pdmodel.interactive.form.PDAcroForm(doc)
            doc.save(out)
        }
        return out.toByteArray()
    }

    private fun stream(bytes: ByteArray): Uri {
        val uri = Uri.parse("content://w7b3.fixture/${System.nanoTime()}.pdf")
        shadowOf(app.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        return uri
    }

    private fun import(
        bytes: ByteArray,
        name: String = "Fictional PDF",
        pages: List<Int>? = null,
        uri: Uri = stream(bytes)
    ): ScanDocument? = runBlocking {
        repo.importPdfAsScanPlanned(
            uri = uri,
            name = name,
            onPlan = { plan ->
                assertTrue(
                    "eligible source keeps text",
                    plan.digital is DigitalOffer.KeepText
                )
                if (pages == null) ScanRepository.ImportDecision.All
                else ScanRepository.ImportDecision.Pages(pages)
            }
        )
    }

    private fun textOf(doc: ScanDocument): String {
        val engine = DigitalEngineProvider.create(app)
        return try {
            engine.open(doc.authoritativePdf).use { handle ->
                engine.extractText(handle).joinToString("\n") { it.text }
            }
        } finally {
            engine.close()
        }
    }

    private fun indexer(): OcrIndexer =
        OcrIndexer(repo, CoroutineScope(Dispatchers.Unconfined), autoRun = false)

    private fun liveRoot() = repo.digitalStorage.existingRoot(DigitalStorage.LIVE)

    // ---------------------------------------------------------------- tests

    @Test
    fun ImportKeepsExactBytesAfterSourceDeleted() {
        val bytes = digitalPdf(3, "KEPT")
        val source = File(app.cacheDir, "source-${System.nanoTime()}.pdf").apply { writeBytes(bytes) }
        val uri = Uri.fromFile(source)
        val doc = runBlocking {
            repo.importPdfAsScanPlanned(
                uri = uri,
                name = "Fictional imported",
                onPlan = { ScanRepository.ImportDecision.All }
            )
        }
        assertNotNull(doc)
        doc!!
        assertEquals(ContentKind.DIGITAL, doc.contentKind)
        assertEquals(bytes.size.toLong(), doc.authoritativePdf.length())
        assertArrayEquals(bytes, doc.authoritativePdf.readBytes())
        // The picked file disappears after import; the library copy is still exact.
        assertTrue(source.delete())
        assertArrayEquals(bytes, doc.authoritativePdf.readBytes())
        assertEquals(Sha256.of(doc.authoritativePdf), doc.contentSha256)
        assertTrue(textOf(doc).contains("KEPT page 1"))
    }

    @Test
    fun RangeNeverExportsExcludedPage() {
        val bytes = digitalPdf(3, "CHOSEN", secretPage = 3)
        val doc = import(bytes, pages = listOf(0, 1))
        assertNotNull(doc)
        doc!!
        assertEquals(2, doc.pageCount)
        val text = textOf(doc)
        assertTrue("chosen text kept", text.contains("CHOSEN page 1"))
        assertTrue("chosen text kept", text.contains("CHOSEN page 2"))
        assertFalse("excluded page text is not in the copy", text.contains("SECRET-EXCLUDED"))
        val raw = doc.authoritativePdf.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("no excluded page object remains", raw.contains("SECRET-EXCLUDED"))
    }

    @Test
    fun RefusedPdfRequiresImageConsentOnBothDoors() {
        // The engine preflight refuses a scripted PDF before any conversion. The shared
        // door test (W7b3ImportConsentTest) proves both doors then show the D1 consent;
        // this proof is that no raster work or document starts without the choice.
        val refusal = runBlocking { repo.digitalImport.probe(app, stream(javascriptPdf())) }
        assertEquals(
            DigitalImport.Probe.Refused(DigitalRefusal.INTERACTIVE_FORM, 1),
            refusal
        )
        assertTrue("no document published by the preflight", repo.listDocuments().isEmpty())
    }

    @Test
    fun CancelDoesNotPublish() {
        val bytes = digitalPdf(2, "CANCEL")
        val cancelled = runBlocking {
            repo.importPdfAsScanPlanned(
                uri = stream(bytes),
                name = "Fictional cancelled",
                onPlan = { ScanRepository.ImportDecision.Cancel }
            )
        }
        assertNull(cancelled)
        assertTrue(repo.listDocuments().isEmpty())
        assertTrue(
            "no digital staging survives",
            repo.digitalStorage.dirs(DigitalStorage.STAGING).isEmpty()
        )
        // Cancel delivered immediately before the irreversible publish (not only at the start).
        DigitalImport.beforePublish = { throw CancellationException("cancelled at publish") }
        try {
            runBlocking {
                repo.importPdfAsScanPlanned(
                    uri = stream(bytes),
                    name = "Fictional cancelled late",
                    onPlan = { ScanRepository.ImportDecision.All }
                )
            }
            throw AssertionError("a cancel before publish must not return a document")
        } catch (_: CancellationException) {
        }
        assertTrue(repo.listDocuments().isEmpty())
        assertTrue(repo.digitalStorage.dirs(DigitalStorage.STAGING).isEmpty())
        assertTrue("no live document", liveRoot().listFiles().orEmpty().isEmpty())
    }

    @Test
    fun CacheEvictionKeepsSelectableText() {
        val bytes = digitalPdf(2, "SELECTABLE")
        val doc = import(bytes)!!
        assertEquals(0, runBlocking { indexer().indexNow(doc.id) })
        val stored = repo.ocrDoc(doc.id)
        assertEquals(2, stored.size)
        assertTrue(stored.values.any { it.contains("SELECTABLE page 1") })
        // A rendered preview is a derived cache; a one-byte budget evicts it.
        DigitalPreviews.render(app, doc, 0)
        DigitalPreviews.render(app, doc, 1)
        val preview0 = DigitalPreviews.file(app, doc, 0)!!
        val preview1 = DigitalPreviews.file(app, doc, 1)!!
        assertTrue("preview 1 was written", preview0.isFile)
        assertTrue("preview 2 was written", preview1.isFile)
        DigitalPreviews.prune(app, budget = 1)
        assertFalse("eviction removed preview 1", preview0.exists())
        assertFalse("eviction removed preview 2", preview1.exists())
        // Losing every preview changes no page, no PDF and no selectable text.
        assertEquals(bytes.size.toLong(), doc.authoritativePdf.length())
        assertEquals(2, repo.ocrDoc(doc.id).size)
        assertTrue(repo.ocrDoc(doc.id).values.any { it.contains("SELECTABLE page 2") })
        assertEquals(2, repo.getDocument(doc.id)!!.pageCount)
    }

    @Test
    fun SearchDoesNotRewritePdf() {
        val bytes = digitalPdf(2, "INDEXED")
        val doc = import(bytes)!!
        val before = DigitalStorage.boundedHash(doc.authoritativePdf)
        val pagesBefore = doc.pageCount
        assertEquals(0, runBlocking { indexer().indexNow(doc.id) })
        repo.refreshPdfAfterIndex(doc.id)
        val after = DigitalStorage.boundedHash(doc.authoritativePdf)
        assertEquals("indexing never rewrites the canonical PDF", before, after)
        assertEquals(pagesBefore, repo.getDocument(doc.id)!!.pageCount)
        assertTrue(repo.ocrDoc(doc.id).values.any { it.contains("INDEXED page 1") })
        assertFalse("searchable-text flag is not a licence to rebuild", doc.pageFiles.isNotEmpty())
    }

    @Test
    fun ReceiptCannotShareOriginalOrStaleRevision() {
        val bytes = digitalPdf(2, "SHARE")
        val doc = import(bytes)!!
        val receipt = repo.digitalReceipt(doc.id, doc.contentGeneration, doc.contentSha256)
        assertNotNull("a fresh verified revision has a receipt", receipt)
        assertEquals(doc.contentSha256, receipt!!.sha256)
        // The share path always hands out a fresh copy under the FileProvider share tree;
        // the canonical digital folder is never exposed by the provider config.
        val uris = runBlocking {
            ShareUtils.namedUris(app, listOf(receipt.file to "Fictional.pdf"))
        }
        assertEquals(1, uris.size)
        val path = uris[0].path.orEmpty()
        assertFalse("the canonical digital path is never exposed", path.contains("digital_documents_v1"))
        assertTrue("the recipient gets a fresh copy (path=$path)", path.contains("share"))
        val config = moduleRoot().resolve("src/main/res/xml/file_paths.xml")
        assertTrue(config.isFile)
        val xml = config.readText()
        assertFalse("FileProvider must not map the digital root", xml.contains("digital_documents"))

        // A concurrent replacement invalidates the receipt this screen holds.
        val live = File(liveRoot(), doc.id)
        File(live, DigitalStorage.PDF).writeBytes(digitalPdf(1, "REPLACED"))
        assertNull(
            "stale revision is not shared",
            repo.digitalReceipt(doc.id, doc.contentGeneration, doc.contentSha256)
        )
        assertNull(repo.digitalReceipt(doc.id))
    }

    @Test
    fun ImportDiscardRestoresExactBytes() {
        val bytes = digitalPdf(2, "DISCARD")
        val doc = import(bytes)!!
        val pdfBefore = doc.authoritativePdf.readBytes()
        val manifestBefore = File(doc.authoritativePdf.parentFile, DigitalStorage.PAGES).readBytes()
        val generation = doc.contentGeneration
        val store = ImportDiscardStore(app, repo)
        val token = store.discard(doc.id, 60_000)
        assertNull("discarded import is hidden", repo.getDocument(doc.id))
        assertEquals(doc.id, store.restore(token.key))
        val restored = repo.getDocument(doc.id)!!
        assertArrayEquals("exact canonical bytes", pdfBefore, restored.authoritativePdf.readBytes())
        assertArrayEquals(
            "exact page manifest",
            manifestBefore,
            File(restored.authoritativePdf.parentFile, DigitalStorage.PAGES).readBytes()
        )
        assertEquals(generation, restored.contentGeneration)
        assertTrue(textOf(restored).contains("DISCARD page 1"))
    }

    @Test
    fun AutoExportFailureDoesNotLie() {
        val doc = import(digitalPdf(1, "EXPORT"))!!
        Prefs.setAutoCopyToDocuments(app, true)
        AutoExport.save = { _, _, _ -> throw IOException("disk full") }
        val failed = AutoExport.afterSave(app, repo, doc)
        assertEquals(app.getString(R.string.digital_export_failed), failed)
        assertTrue("library copy is untouched", repo.getDocument(doc.id) != null)
        assertTrue("no export receipt is recorded", repo.exportRecordsOf(doc.id).isEmpty())

        val savedUri = Uri.parse("content://w7b3.exports/Fictional.pdf")
        AutoExport.save = { _, _, _ ->
            com.scanwhirl.app.util.DownloadSaver.SavedFile(savedUri, "Fictional.pdf")
        }
        val ok = AutoExport.afterSave(app, repo, doc)
        assertTrue(ok!!.contains("Documents/ScanWhirl"))
        assertEquals(1, repo.exportRecordsOf(doc.id).size)

        // A stale receipt writes nothing and never claims a phone copy.
        val live = File(liveRoot(), doc.id)
        File(live, DigitalStorage.PDF).writeBytes(digitalPdf(1, "STALE"))
        Prefs.setAutoCopyToDocuments(app, true)
        assertNull("stale revision is not exported", AutoExport.afterSave(app, repo, doc))
    }

    @Test
    fun ProtectRefusesDigitalWithoutTouchingBytes() {
        val bytes = digitalPdf(1, "PROTECT")
        val doc = import(bytes)!!
        try {
            runBlocking { repo.protectPdf(doc.id, "fictional-password") }
            throw AssertionError("digital protect must be refused until W7b-7")
        } catch (e: IOException) {
            assertEquals(app.getString(R.string.digital_tool_unavailable), e.message)
        }
        assertArrayEquals(bytes, doc.authoritativePdf.readBytes())
        assertEquals(ContentKind.DIGITAL, repo.getDocument(doc.id)!!.contentKind)
    }

    @Test
    fun DeletePurgesDigitalTextAndPreview() {
        val doc = import(digitalPdf(1, "UNIQUE-DELETE-MARKER"))!!
        assertEquals(0, runBlocking { indexer().indexNow(doc.id) })
        DigitalPreviews.render(app, doc, 0)
        val index = File(repo.digitalIndexRoot(), doc.id)
        assertTrue("index exists before delete", index.isDirectory)
        assertTrue("preview exists before delete", DigitalPreviews.file(app, doc, 0)!!.isFile)

        repo.deleteDocument(doc.id)
        assertNull("document is gone", repo.getDocument(doc.id))
        assertDerivedGone(doc.id)
        assertNoFileContains("UNIQUE-DELETE-MARKER")
    }

    @Test
    fun TrashPurgePurgesDigitalTextAndPreview() {
        val doc = import(digitalPdf(1, "UNIQUE-TRASH-MARKER"))!!
        assertEquals(0, runBlocking { indexer().indexNow(doc.id) })
        DigitalPreviews.render(app, doc, 0)
        val key = repo.moveToTrash(doc.id)
        assertTrue(key!!.startsWith("digital:"))
        assertTrue("trash keeps the searchable state out of the live index",
            !File(repo.digitalIndexRoot(), doc.id).exists())
        repo.deleteFromTrash(key)
        assertDerivedGone(doc.id)
        assertNoFileContains("UNIQUE-TRASH-MARKER")
    }

    @Test
    fun CancelInsideStagingOrAtRenameDoesNotPublish() = runBlocking {
        for (step in listOf("digital:pdf_synced", "digital:before_rename")) {
            val bytes = digitalPdf(2, "CANCEL-$step")
            var cancelled = false
            var job: Job? = null
            OpFaults.hook = { at ->
                if (at == step) {
                    cancelled = true
                    job?.cancel()
                }
            }
            try {
                val scope = CoroutineScope(Dispatchers.Default)
                job = scope.launch {
                    try {
                        repo.importPdfAsScanPlanned(
                            uri = stream(bytes),
                            name = "Cancelled at $step",
                            onPlan = { ScanRepository.ImportDecision.All }
                        )
                    } catch (_: CancellationException) {
                    }
                }
                job.join()
            } finally {
                OpFaults.reset()
            }
            assertTrue("the $step seam was reached", cancelled)
            assertTrue("no live document after cancel at $step", repo.listDocuments().isEmpty())
            assertTrue(
                "no digital staging after cancel at $step",
                repo.digitalStorage.dirs(DigitalStorage.STAGING).isEmpty()
            )
            assertTrue(
                "no probe copy after cancel at $step",
                File(app.cacheDir, "digital_import").listFiles().orEmpty().isEmpty()
            )
        }
    }

    @Test
    fun ImageOnlyPdfKeepsItsBytesButDoesNotClaimText() {
        val blank = ByteArrayOutputStream().also { out ->
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.save(out)
            }
        }.toByteArray()
        var hasText: Boolean? = null
        val doc = runBlocking {
            repo.importPdfAsScanPlanned(
                uri = stream(blank),
                name = "Fictional image-only",
                onPlan = { plan ->
                    hasText = (plan.digital as? DigitalOffer.KeepText)?.hasText
                    ScanRepository.ImportDecision.All
                }
            )
        }
        assertEquals(false, hasText)
        assertNotNull(doc)
        assertArrayEquals(blank, doc!!.authoritativePdf.readBytes())
    }

    @Test
    fun ProbeCacheOrphanIsSweptAtColdStartAndLiveIndexKept() {
        val doc = import(digitalPdf(1, "SWEEP-LIVE"))!!
        assertEquals(0, runBlocking { indexer().indexNow(doc.id) })
        DigitalPreviews.render(app, doc, 0)
        val orphanProbe = File(File(app.cacheDir, "digital_import").apply { mkdirs() }, "probe-orphan.pdf")
        orphanProbe.writeBytes(digitalPdf(1, "ORPHAN-PROBE"))
        com.scanwhirl.app.util.PrivacySweep.run(app)
        assertFalse("an abandoned probe copy is swept", orphanProbe.exists())
        assertTrue("a live document's index survives", File(repo.digitalIndexRoot(), doc.id).isDirectory)
        assertTrue(
            "a live document's preview survives",
            DigitalPreviews.file(app, doc, 0)!!.isFile
        )
        // An index with no live authority is an orphan too.
        repo.deleteDocument(doc.id)
        val orphanIndex = File(repo.digitalIndexRoot(), "orphan123").apply { mkdirs() }
        File(orphanIndex, "ocr.txt").writeText("orphan")
        com.scanwhirl.app.util.PrivacySweep.run(app)
        assertFalse("an orphan index is swept", orphanIndex.exists())
    }

    @Test
    fun EncryptedPdfIsClassifiedBeforeAnyConsent() = runBlocking {
        val plain = File(app.cacheDir, "plain-${System.nanoTime()}.pdf").apply {
            writeBytes(digitalPdf(1, "ENCRYPTED"))
        }
        val encrypted = File(app.cacheDir, "encrypted-${System.nanoTime()}.pdf")
        com.scanwhirl.app.util.PdfEncryptor.encrypt(plain, encrypted, "fictional-password")
        val probe = repo.digitalImport.probe(app, Uri.fromFile(encrypted))
        assertEquals(DigitalImport.Probe.Refused(DigitalRefusal.ENCRYPTED), probe)
    }

    @Test
    fun MultiShareAndZipUseTheVerifiedReceipt() {
        val doc = import(digitalPdf(1, "MULTI"))!!
        val receipt = repo.digitalReceipt(doc.id, doc.contentGeneration, doc.contentSha256)!!
        val items = ShareUtils.documentItems(listOf(doc), app)
        assertEquals(1, items.size)
        assertEquals(receipt.file.canonicalFile, items.first().first.canonicalFile)

        File(File(liveRoot(), doc.id), DigitalStorage.PDF).writeBytes(digitalPdf(1, "STALE"))
        assertTrue("a stale digital revision is not handed out", ShareUtils.documentItems(listOf(doc), app).isEmpty())
        val zip = File(app.cacheDir, "stale.zip")
        try {
            com.scanwhirl.app.util.ZipExporter.export(listOf(doc), zip, app)
            throw AssertionError("a stale digital revision must not be zipped")
        } catch (_: IllegalArgumentException) {
        }
        assertFalse(zip.exists())
    }

    @Test
    fun AtlasFixtureIsEligibleDigital() {
        val bytes = android.util.Base64.decode(
            "JVBERi0xLjQKJeLjz9MKMSAwIG9iago8PCAvVHlwZSAvQ2F0YWxvZyAvUGFnZXMgMiAwIFIgPj4KZW5kb2JqCjIgMCBvYmoKPDwgL1R5cGUgL1BhZ2VzIC9LaWRzIFs0IDAgUiA2IDAgUiA4IDAgUl0gL0NvdW50IDMgPj4KZW5kb2JqCjMgMCBvYmoKPDwgL1R5cGUgL0ZvbnQgL1N1YnR5cGUgL1R5cGUxIC9CYXNlRm9udCAvSGVsdmV0aWNhID4+CmVuZG9iago0IDAgb2JqCjw8IC9UeXBlIC9QYWdlIC9QYXJlbnQgMiAwIFIgL01lZGlhQm94IFswIDAgNTk1IDg0Ml0gL1Jlc291cmNlcyA8PCAvRm9udCA8PCAvRjEgMyAwIFIgPj4gPj4gL0NvbnRlbnRzIDUgMCBSID4+CmVuZG9iago1IDAgb2JqCjw8IC9MZW5ndGggMTM1ID4+CnN0cmVhbQpCVAovRjEgMjIgVGYKNjAgNzYwIFRkCihhdGxhcy1xYS1maXh0dXJlIC8gZmljdGlvbmFsIHBhZ2UgMSkgVGoKMCAtMzQgVGQKKFNlbGYtYXV0aG9yZWQgU2NhbldoaXJsIGF0bGFzIGZpeHR1cmUsIG5vIHJlYWwgY29udGVudCkgVGoKRVQKZW5kc3RyZWFtCmVuZG9iago2IDAgb2JqCjw8IC9UeXBlIC9QYWdlIC9QYXJlbnQgMiAwIFIgL01lZGlhQm94IFswIDAgNTk1IDg0Ml0gL1Jlc291cmNlcyA8PCAvRm9udCA8PCAvRjEgMyAwIFIgPj4gPj4gL0NvbnRlbnRzIDcgMCBSID4+CmVuZG9iago3IDAgb2JqCjw8IC9MZW5ndGggMTM1ID4+CnN0cmVhbQpCVAovRjEgMjIgVGYKNjAgNzYwIFRkCihhdGxhcy1xYS1maXh0dXJlIC8gZmljdGlvbmFsIHBhZ2UgMikgVGoKMCAtMzQgVGQKKFNlbGYtYXV0aG9yZWQgU2NhbldoaXJsIGF0bGFzIGZpeHR1cmUsIG5vIHJlYWwgY29udGVudCkgVGoKRVQKZW5kc3RyZWFtCmVuZG9iago4IDAgb2JqCjw8IC9UeXBlIC9QYWdlIC9QYXJlbnQgMiAwIFIgL01lZGlhQm94IFswIDAgNTk1IDg0Ml0gL1Jlc291cmNlcyA8PCAvRm9udCA8PCAvRjEgMyAwIFIgPj4gPj4gL0NvbnRlbnRzIDkgMCBSID4+CmVuZG9iago5IDAgb2JqCjw8IC9MZW5ndGggMTM1ID4+CnN0cmVhbQpCVAovRjEgMjIgVGYKNjAgNzYwIFRkCihhdGxhcy1xYS1maXh0dXJlIC8gZmljdGlvbmFsIHBhZ2UgMykgVGoKMCAtMzQgVGQKKFNlbGYtYXV0aG9yZWQgU2NhbldoaXJsIGF0bGFzIGZpeHR1cmUsIG5vIHJlYWwgY29udGVudCkgVGoKRVQKZW5kc3RyZWFtCmVuZG9iagp4cmVmCjAgMTAKMDAwMDAwMDAwMCA2NTUzNSBmIAowMDAwMDAwMDE1IDAwMDAwIG4gCjAwMDAwMDAwNjQgMDAwMDAgbiAKMDAwMDAwMDEzMyAwMDAwMCBuIAowMDAwMDAwMjAzIDAwMDAwIG4gCjAwMDAwMDAzMjkgMDAwMDAgbiAKMDAwMDAwMDUxNSAwMDAwMCBuIAowMDAwMDAwNjQxIDAwMDAwIG4gCjAwMDAwMDA4MjcgMDAwMDAgbiAKMDAwMDAwMDk1MyAwMDAwMCBuIAp0cmFpbGVyCjw8IC9TaXplIDEwIC9Sb290IDEgMCBSID4+CnN0YXJ0eHJlZgoxMTM5CiUlRU9GCg==",
            android.util.Base64.NO_WRAP
        )
        val file = File(app.cacheDir, "atlas-fixture-.pdf").apply { writeBytes(bytes) }
        val engine = DigitalEngineProvider.create(app)
        try {
            val inspection = engine.inspect(file)
            assertEquals(3, inspection.pageCount)
            assertTrue("the fixture has text", inspection.hasText)
        } catch (e: com.scanwhirl.app.pdf.engine.PdfEngineError) {
            throw AssertionError(
                "atlas fixture refused: {e.javaClass.simpleName}: {e.message}", e
            )
        } finally {
            engine.close()
        }
    }
    // ---------------------------------------------------------------- utility

    private fun assertDerivedGone(id: String) {
        assertFalse(
            "digital preview cache is gone",
            File(File(app.cacheDir, "digital_previews"), id).exists()
        )
        assertFalse(
            "digital text index is gone",
            File(repo.digitalIndexRoot(), id).exists()
        )
    }

    /** No file under the app's private roots still contains [marker]. */
    private fun assertNoFileContains(marker: String) {
        val needle = marker.toByteArray(Charsets.UTF_8)
        val roots = listOf(app.filesDir, app.cacheDir)
        roots.forEach { root ->
            root.walkTopDown().filter { it.isFile && it.length() in 1..(4L * 1024 * 1024) }
                .forEach { file ->
                    val bytes = try { file.readBytes() } catch (_: Exception) { return@forEach }
                    if (bytes.indexOfSubarray(needle) >= 0) {
                        throw AssertionError("plaintext page text survived in ${file.absolutePath}")
                    }
                }
        }
    }

    private fun ByteArray.indexOfSubarray(needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > size) return -1
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun moduleRoot(): File {
        val candidates = listOf(File(""), File("app"), File(".."), File("../app"))
        for (candidate in candidates) {
            if (File(candidate, "src/main/AndroidManifest.xml").isFile) return candidate.absoluteFile
        }
        throw AssertionError("could not locate the app module from ${File("").absolutePath}")
    }

    private fun assertArrayEquals(expected: ByteArray, actual: ByteArray) {
        org.junit.Assert.assertArrayEquals(expected, actual)
    }

    private fun assertArrayEquals(message: String, expected: ByteArray, actual: ByteArray) {
        org.junit.Assert.assertArrayEquals(message, expected, actual)
    }
}
