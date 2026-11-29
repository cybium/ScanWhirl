package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.vault.VaultSession
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.scanwhirl.app.util.pdfengine.PdfStampFixtures
import com.scanwhirl.app.util.pdfengine.StampBox
import com.scanwhirl.app.util.pdfengine.StampMark
import com.scanwhirl.app.util.pdfengine.PageStampMarks
import com.tom_roush.pdfbox.pdmodel.PDDocument
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Harm prevented: a J3/J4 save can never publish an unverified or stale copy, a failed
 * verification leaves no library document, a redacted copy's derived index is purged (and
 * cannot be rebuilt from the burned page), and the source document stays byte-identical.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DigitalStampStoreTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var store: DigitalStampStore
    private val flags get() = app.getSharedPreferences("digital_capabilities", 0)
    private val roots = listOf(
        DigitalStorage.LIVE, DigitalStorage.TRASH, DigitalStorage.ESCROW,
        DigitalStorage.STAGING, DigitalStorage.DRAFTS, "documents", "trash",
        "import_discard", "drafts", "digital_index_v1", "digital_paper", "vault2"
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        VaultSession.close()
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        File(app.cacheDir, "digital_previews").deleteRecursively()
        File(app.cacheDir, "digital_stamp").deleteRecursively()
        flags.edit().clear()
            .putBoolean("digital_store_read", true)
            .putBoolean("digital_import", true)
            .putBoolean("digital_overlay", true)
            .putBoolean("digital_redact", true)
            .commit()
        ScanRepository.usableSpace = { Long.MAX_VALUE }
        store = DigitalStampStore(
            app,
            repo,
            DigitalStampCapabilities(overlay = true, redact = true)
        ) {
            PdfBoxDigitalEngine(
                app,
                workDir = File(app.cacheDir, "stamp-engine-${UUID.randomUUID()}"),
                enforceWorkerThread = false
            )
        }
    }

    @After
    fun tearDown() {
        OpFaults.reset()
        DigitalStorage.verificationProbe = null
        DigitalStorage.clearVerificationCacheForTests()
        Durable.resetForTests()
        ScanRepository.resetTestSeams()
        SafePublish.resetForTests()
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        File(app.cacheDir, "digital_previews").deleteRecursively()
        File(app.cacheDir, "digital_stamp").deleteRecursively()
        flags.edit().clear().commit()
        VaultSession.close()
    }

    private fun pageRefs(file: File): List<PageRef> = PDDocument.load(file).use { doc ->
        (0 until doc.numberOfPages).map { index ->
            val page = doc.getPage(index)
            val media = page.mediaBox
            val crop = page.cropBox
            PageRef(
                id = UUID.randomUUID().toString(),
                index = index,
                mediaBox = PageBox(
                    media.lowerLeftX.toDouble(), media.lowerLeftY.toDouble(),
                    media.upperRightX.toDouble(), media.upperRightY.toDouble()
                ),
                cropBox = PageBox(
                    crop.lowerLeftX.toDouble(), crop.lowerLeftY.toDouble(),
                    crop.upperRightX.toDouble(), crop.upperRightY.toDouble()
                ),
                rotation = page.rotation,
                kind = PageKind.DIGITAL,
                originIndex = index
            )
        }
    }

    private fun publish(fixture: ByteArray, name: String = "Fictional form"): ScanDocument {
        val input = File(app.cacheDir, "stamp-input-${UUID.randomUUID()}.pdf")
        input.writeBytes(fixture)
        return try {
            repo.digitalTransaction.publish(input, name, UUID.randomUUID().toString(), ::pageRefs)
        } finally {
            input.delete()
        }
    }

    private fun topBox(): StampBox = PdfStampFixtures.topBox

    private fun textOf(
        engine: PdfBoxDigitalEngine,
        handle: com.scanwhirl.app.util.pdfengine.DigitalPdfHandle,
        pages: IntArray? = null
    ): String = engine.extractText(handle, pages).use { cursor ->
        buildString {
            while (true) {
                val page = cursor.next() ?: break
                append(page.text).append('\n')
            }
        }
    }

    @Test
    fun redactPublishesOnlyAfterVerificationAndKeepsTheSource() = runBlocking {
        val source = publish(PdfStampFixtures.rich())
        val before = source.pdfFile.readBytes()
        val liveBefore = repo.digitalStorage.liveDirs().size
        val result = store.beginReview(source.id).redact(mapOf(0 to listOf(topBox())), "Hidden")

        assertTrue(result.verified)
        assertTrue(result.reopenedInEngine)
        assertTrue(result.derivedDataPurged)
        assertTrue(result.redaction!!.verified)
        assertEquals(PageKind.REDACTED_IMAGE, result.document.pageRefs[0].kind)
        assertEquals(PageKind.DIGITAL, result.document.pageRefs[1].kind)
        assertEquals(result.redaction.pdfSha256, result.document.contentSha256)
        assertArrayEquals("the source must stay byte-identical", before, source.pdfFile.readBytes())
        assertNotNull(repo.getDocument(result.document.id))
        assertEquals(liveBefore + 1, repo.digitalStorage.liveDirs().size)
        assertTrue(repo.digitalStorage.dirs(DigitalStorage.STAGING).isEmpty())
        assertFalse(File(result.document.pdfFile.parentFile, ".ready").exists())
        assertFalse(File(result.document.pdfFile.parentFile, ".intent").exists())

        val kept = PdfBoxDigitalEngine(app,
            workDir = File(app.cacheDir, "read-${UUID.randomUUID()}"),
            enforceWorkerThread = false)
        try {
            val handle = kept.open(result.document.pdfFile)
            val text = textOf(kept, handle, intArrayOf(1, 2))
            handle.close()
            assertTrue(text.contains("PUBLIC_KEEP_TWO"))
            assertTrue(text.replace(Regex("\\s+"), "").contains("PUBLIC_ROTATED_THREE"))
            PdfStampFixtures.allSecrets.forEach { assertFalse(text.contains(it)) }
        } finally {
            kept.close()
        }
    }

    @Test
    fun reviewInvalidatedAfterEditNeverPublishes() = runBlocking {
        val source = publish(PdfStampFixtures.rich())
        val session = store.beginReview(source.id)
        val liveBefore = repo.digitalStorage.liveDirs().size
        val dir = source.pdfFile.parentFile!!
        try {
            // A second producer changed the canonical bytes after the review captured them.
            source.pdfFile.appendBytes("\n% edited after review\n".toByteArray())
            val newHash = Sha256.of(source.pdfFile)
            val manifest = DigitalStorage.encodePages(newHash, source.pageRefs)
                .toByteArray(Charsets.UTF_8)
            File(dir, DigitalStorage.PAGES).writeBytes(manifest)
            val metaFile = File(dir, DigitalStorage.META)
            val lines = metaFile.readLines().toMutableList()
            lines.replaceAll { line ->
                when {
                    line.startsWith("pdf_sha256=") -> "pdf_sha256=$newHash"
                    line.startsWith("pdf_bytes=") -> "pdf_bytes=${source.pdfFile.length()}"
                    line.startsWith("page_manifest_sha256=") ->
                        "page_manifest_sha256=${Sha256.of(manifest)}"
                    else -> line
                }
            }
            Durable.atomicWriteText(metaFile, lines.joinToString("\n") + "\n")
            DigitalStorage.verify(dir)
            try {
                session.redact(mapOf(0 to listOf(topBox())), "Hidden")
                fail("a stale review must refuse")
            } catch (e: DigitalStampException) {
                assertEquals(DigitalStampException.Reason.STALE_REVIEW, e.reason)
            }
            assertEquals(liveBefore, repo.digitalStorage.liveDirs().size)
            assertTrue(repo.digitalStorage.dirs(DigitalStorage.STAGING).isEmpty())
        } finally {
            // Leave no half-edited authority for the next test.
            source.pdfFile.delete()
            dir.deleteRecursively()
        }
    }

    @Test
    fun redactedIndexNeverResurrects() = runBlocking {
        val source = publish(PdfStampFixtures.rich())
        var newId: String? = null
        store.afterPublishProbe = { document ->
            newId = document.id
            // Simulate an indexer that raced the publication and wrote the secret.
            val index = File(app.filesDir, "digital_index_v1/${document.id}")
            index.mkdirs()
            File(index, "page_1.txt").writeText(PdfStampFixtures.TEXT_SECRET)
            val preview = File(app.cacheDir, "digital_previews/${document.id}/0")
            preview.mkdirs()
            File(preview, "page.txt").writeText(PdfStampFixtures.TEXT_SECRET)
        }
        val result = store.beginReview(source.id).redact(mapOf(0 to listOf(topBox())), "Hidden")
        assertTrue(result.verified)
        assertTrue(result.derivedDataPurged)
        val id = requireNotNull(newId)
        assertFalse(
            "the redacted index survived",
            File(app.filesDir, "digital_index_v1/$id").exists()
        )
        assertFalse(
            "the redacted preview survived",
            File(app.cacheDir, "digital_previews/$id").exists()
        )
        val indexRoot = File(app.filesDir, "digital_index_v1")
        indexRoot.walkTopDown().filter { it.isFile }.forEach { file ->
            assertFalse("the secret resurrected in ${file.name}", file.readText().contains(PdfStampFixtures.TEXT_SECRET))
        }
        // Nothing in the published bytes can rebuild the secret on the burned page.
        val text = PdfBoxDigitalEngine(app,
            workDir = File(app.cacheDir, "verify-${UUID.randomUUID()}"),
            enforceWorkerThread = false).use { engine ->
            val handle = engine.open(result.document.pdfFile)
            try {
                textOf(engine, handle, intArrayOf(0))
            } finally {
                handle.close()
            }
        }
        assertTrue(text.trim().isEmpty())
    }

    @Test
    fun verificationFailureNeverPublishes() = runBlocking {
        val source = publish(PdfStampFixtures.rich())
        val before = source.pdfFile.readBytes()
        val liveBefore = repo.digitalStorage.liveDirs().size
        store.beforePublishProbe = { throw IOException("synthetic verification failure") }
        try {
            store.beginReview(source.id).redact(mapOf(0 to listOf(topBox())), "Hidden")
            fail("a failed check must not publish")
        } catch (_: IOException) {
        }
        assertEquals(liveBefore, repo.digitalStorage.liveDirs().size)
        assertTrue(repo.digitalStorage.dirs(DigitalStorage.STAGING).isEmpty())
        assertArrayEquals(before, source.pdfFile.readBytes())
        assertNull(repo.getDocument(source.id)?.takeIf { it.contentSha256 != source.contentSha256 })
    }

    @Test
    fun overlayPublishesAVerifiedCopyAndKeepsTheOriginalSelectable() = runBlocking {
        val source = publish(PdfStampFixtures.overlay(), "Fictional overlay")
        val before = source.pdfFile.readBytes()
        val result = store.beginReview(source.id).overlay(
            listOf(
                PageStampMarks(
                    0,
                    listOf(
                        StampMark.Text("MARK_ALPHA_111", StampBox(0.1f, 0.5f, 0.5f, 0.6f)),
                        StampMark.Date("2026-11-29", StampBox(0.55f, 0.1f, 0.9f, 0.18f))
                    )
                )
            ),
            "Signed"
        )
        assertTrue(result.verified)
        assertTrue(result.reopenedInEngine)
        assertTrue(result.overlay!!.verified)
        assertEquals(com.scanwhirl.app.util.pdfengine.SignatureValidityClaim.NONE, result.signatureValidityClaim)
        assertArrayEquals(before, source.pdfFile.readBytes())
        assertEquals(PageKind.DIGITAL, result.document.pageRefs[0].kind)
        val engine = PdfBoxDigitalEngine(app,
            workDir = File(app.cacheDir, "overlay-read-${UUID.randomUUID()}"),
            enforceWorkerThread = false)
        try {
            val handle = engine.open(result.document.pdfFile)
            val text = textOf(engine, handle)
            assertTrue(text, text.replace(Regex("\\s+"), "").contains("ORIGINALOVERLAYBASE"))
            assertTrue(text, text.replace(Regex("\\s+"), "").contains("MARK_ALPHA_111"))
            assertTrue(text, text.replace(Regex("\\s+"), "").contains("2026-11-29"))
            handle.close()
        } finally {
            engine.close()
        }
    }

    @Test
    fun overlayAndRedactRefuseADisabledCapability() = runBlocking {
        val source = publish(PdfStampFixtures.rich())
        val disabled = DigitalStampStore(
            app, repo, DigitalStampCapabilities(overlay = false, redact = false)
        ) {
            PdfBoxDigitalEngine(app, workDir = File(app.cacheDir, "off-${UUID.randomUUID()}"),
                enforceWorkerThread = false)
        }
        val session = disabled.beginReview(source.id)
        try {
            session.redact(mapOf(0 to listOf(topBox())), null)
            fail("redaction must be disabled")
        } catch (e: DigitalStampException) {
            assertEquals(DigitalStampException.Reason.CAPABILITY_DISABLED, e.reason)
        }
        try {
            session.overlay(
                listOf(PageStampMarks(0, listOf(StampMark.Text("X", StampBox(0.1f, 0.1f, 0.2f, 0.2f))))),
                null
            )
            fail("overlay must be disabled")
        } catch (e: DigitalStampException) {
            assertEquals(DigitalStampException.Reason.CAPABILITY_DISABLED, e.reason)
        }
    }
}
