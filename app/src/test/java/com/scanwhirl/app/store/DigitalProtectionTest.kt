package com.scanwhirl.app.store

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.ContentKind
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.backup.FullBackup
import com.scanwhirl.app.store.vault.DigitalVaultFixture
import com.scanwhirl.app.store.vault.VaultSession
import com.scanwhirl.app.util.DigitalProtection
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.ShareUtils
import com.scanwhirl.app.util.pdfengine.DigitalPdfGate
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.Loader
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * W7b-7: digital protection. Harm prevented: a protected digital PDF must keep its selectable
 * text, must never leave a plaintext copy in the library, cache or Trash, must refuse a wrong or
 * stale password, and must survive an interrupted swap without exposing the previous plaintext.
 * All PDFs are fictional; the independent text reader is Apache PDFBox 3.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DigitalProtectionTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private val flags get() = app.getSharedPreferences("digital_capabilities", 0)
    private val password = "W7B7-fictional-pass"

    private val clearRoots = listOf(
        DigitalStorage.LIVE, DigitalStorage.TRASH, DigitalStorage.ESCROW, DigitalStorage.STAGING,
        DigitalStorage.DRAFTS, "digital_protect_v1", "documents", "trash", "vault2",
        ".vault_pending_purge", "op_staging", "digital_previews"
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        VaultSession.close()
        clearAll()
        flags.edit().clear().commit()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
        ScanRepository.usableSpace = { Long.MAX_VALUE }
        Durable.resetForTests()
        OpFaults.reset()
        DigitalStorage.clearVerificationCacheForTests()
        DigitalProtection.resetForTests()
        installEngineFactory()
    }

    /** The W7b-1 adapter with real PDFBox on this thread (production binds :pdfengine). */
    private fun installEngineFactory() {
        DigitalProtection.engineFactory = { context ->
            PdfBoxDigitalEngine(
                context,
                DigitalPdfGate(),
                File(context.cacheDir, "w7b7-engine-${System.nanoTime()}"),
                enforceWorkerThread = false
            )
        }
    }

    @After
    fun tearDown() {
        DigitalProtection.resetForTests()
        DigitalStorage.clearVerificationCacheForTests()
        OpFaults.reset()
        Durable.resetForTests()
        ScanRepository.resetTestSeams()
        VaultSession.close()
        clearAll()
        flags.edit().clear().commit()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    private fun clearAll() {
        clearRoots.forEach { File(app.filesDir, it).deleteRecursively() }
        app.filesDir.listFiles().orEmpty()
            .filter { it.name.startsWith("w7b7-") || it.name.startsWith("adoptLocked") || it.name.startsWith("adoptOpen") }
            .forEach { it.deleteRecursively() }
        listOf("documents", "vault_open", "vault_verify", "fullbackup", "digital_previews", "w7b7-preview").forEach {
            File(app.cacheDir, it).deleteRecursively()
        }
        app.cacheDir.listFiles().orEmpty()
            .filter { it.name.startsWith("w7b7-") || it.name.startsWith("preview_") || it.name.startsWith("restore-") }
            .forEach { it.deleteRecursively() }
    }

    private fun enableProtection() {
        flags.edit()
            .putBoolean("digital_store_read", true)
            .putBoolean("digital_import", true)
            .putBoolean(DigitalProtection.FLAG_PROTECT, true)
            .putBoolean(DigitalProtection.FLAG_VAULT, true)
            .commit()
    }

    // ---------------------------------------------------------------- fixtures

    private fun realPdf(name: String, pages: Int, marker: String): File {
        val file = File(app.cacheDir, name)
        PDDocument().use { doc ->
            repeat(pages) { index ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, false).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                    cs.newLineAtOffset(50f, 700f)
                    cs.showText("$marker page ${index + 1}")
                    cs.endText()
                }
            }
            doc.save(file)
        }
        return file
    }

    private fun pageRefs(file: File): List<PageRef> = PDDocument.load(file).use { doc ->
        (0 until doc.numberOfPages).map { index ->
            val page = doc.getPage(index)
            val media = page.mediaBox
            val crop = page.cropBox
            PageRef(
                UUID.randomUUID().toString(), index,
                PageBox(media.lowerLeftX.toDouble(), media.lowerLeftY.toDouble(),
                    media.upperRightX.toDouble(), media.upperRightY.toDouble()),
                PageBox(crop.lowerLeftX.toDouble(), crop.lowerLeftY.toDouble(),
                    crop.upperRightX.toDouble(), crop.upperRightY.toDouble()),
                ((page.rotation % 360) + 360) % 360, PageKind.DIGITAL
            )
        }
    }

    private fun publishDigital(name: String = "Fictional digital report", pages: Int = 2, marker: String = "W7B7-TEXT"): ScanDocument {
        enableProtection()
        val source = realPdf("w7b7-source-${UUID.randomUUID()}.pdf", pages, marker)
        return repo.digitalTransaction.publish(source, name, UUID.randomUUID().toString(), ::pageRefs)
    }

    private fun oracleText(file: File): String = Loader.loadPDF(file).use { doc ->
        org.apache.pdfbox.text.PDFTextStripper().getText(doc)
    }

    private fun rawLatin(file: File): String = file.readBytes().toString(Charsets.ISO_8859_1)

    private fun pdfOf(doc: ScanDocument): File = File(doc.pdfFile.parentFile!!, DigitalStorage.PDF)

    private fun dirOf(doc: ScanDocument): File = doc.pdfFile.parentFile!!

    private fun digitalTrashIds(): List<String> =
        repo.listTrash().filter { it.document.contentKind == ContentKind.DIGITAL }.map { it.originalId }

    private fun stagedPlaintext(): List<File> {
        val root = File(app.filesDir, "op_staging")
        if (!root.isDirectory) return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension.equals("pdf", true) }.toList()
    }

    // ---------------------------------------------------------------- tests

    @Test
    fun ProtectKeepsTextWithoutPlaintextResidue() {
        val doc = publishDigital(marker = "W7B7-SECRET-TEXT")
        val id = doc.id
        val canonical = pdfOf(doc)
        val sourceHash = Sha256.of(canonical)
        assertTrue("the fixture really has selectable text", rawLatin(canonical).contains("W7B7-SECRET-TEXT"))
        assertFalse("the fixture is a plain PDF", PdfProtection.isEncrypted(canonical) == true)

        val locked = DigitalProtection.protect(app, repo, id, password)

        // The canonical bytes are the protected whole file: no page rebuild, no plaintext.
        val encrypted = pdfOf(locked)
        assertEquals("the canonical file was replaced, not duplicated", 1,
            dirOf(locked).listFiles().orEmpty().count { it.extension.equals("pdf", true) })
        assertFalse("the protected canonical holds no page text", rawLatin(encrypted).contains("W7B7-SECRET-TEXT"))
        assertTrue("the canonical is encrypted", PdfProtection.isEncrypted(encrypted) == true)
        assertTrue("the document reports its lock", repo.getDocument(id)!!.isLocked)
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, id))
        assertFalse("the digest changed", sourceHash == Sha256.of(encrypted))
        assertEquals("the page manifest still declares both pages", 2, repo.getDocument(id)!!.pageCount)

        // The only plaintext copies that ever exist are scoped grants; the text survives.
        val grant = DigitalProtection.checkPassword(app, repo, id, password)
        try {
            assertTrue("page 1 text survived", oracleText(grant.previewFile()).contains("W7B7-SECRET-TEXT page 1"))
            assertTrue("page 2 text survived", oracleText(grant.previewFile()).contains("W7B7-SECRET-TEXT page 2"))
        } finally {
            grant.close()
        }
        assertFalse("the scoped preview is gone", File(app.cacheDir, "documents/preview_$id.pdf").exists())
        assertEquals("no plaintext staging survives", emptyList<File>(), stagedPlaintext())
        assertFalse("no preview cache for a protected document",
            File(app.cacheDir, "digital_previews/$id").exists())
        assertTrue("no ordinary Trash entry was made", digitalTrashIds().isEmpty())

        // The export guard refuses an unreadable state and allows the verified encrypted bytes.
        val lockedDoc = repo.getDocument(id)!!
        assertTrue("a properly locked digital PDF may be shared as encrypted bytes",
            DigitalProtection.exportAllowed(app, repo, lockedDoc))
        Prefs.setAutoCopyToDocuments(app, true)
        assertNull("a digital document is never auto-exported", AutoExport.afterSave(app, repo, lockedDoc))

        val unlocked = DigitalProtection.unlock(app, repo, DigitalProtection.checkPassword(app, repo, id, password))
        assertEquals(PdfProtection.State.NONE, DigitalProtection.state(app, repo, id))
        assertFalse(repo.getDocument(unlocked.id)!!.isLocked)
        assertTrue("the unlocked canonical is plain again", PdfProtection.isEncrypted(pdfOf(unlocked)) == false)
        assertTrue("text is still there after unlock", oracleText(pdfOf(unlocked)).contains("W7B7-SECRET-TEXT page 2"))
        assertEquals("the page count is unchanged", 2, repo.getDocument(id)!!.pageCount)
    }

    @Test
    fun WrongPasswordCannotOpenPreview() {
        val doc = publishDigital(marker = "W7B7-WRONG")
        DigitalProtection.protect(app, repo, doc.id, password)

        val wrong = assertThrows(PdfProtection.WrongPassword::class.java) {
            DigitalProtection.checkPassword(app, repo, doc.id, "not-the-password")
        }
        assertNotNull(wrong)
        assertThrows(PdfProtection.WrongPassword::class.java) {
            DigitalProtection.previewCopy(app, repo, doc.id, "not-the-password")
        }
        assertFalse("a wrong password leaves no viewer copy",
            File(app.cacheDir, "documents/preview_${doc.id}.pdf").exists())
        assertEquals("a wrong password leaves no staging", emptyList<File>(), stagedPlaintext())
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, doc.id))
        assertTrue("the canonical is unchanged", PdfProtection.isEncrypted(pdfOf(doc)) == true)
        assertEquals("no Trash entry", emptyList<String>(), digitalTrashIds())

        // A right password does open a verified preview, and closing it removes the copy.
        DigitalProtection.previewCopy(app, repo, doc.id, password).delete()
        assertFalse(File(app.cacheDir, "documents/preview_${doc.id}.pdf").exists())
        assertEquals(emptyList<File>(), stagedPlaintext())
    }

    @Test
    fun StaleGrantCannotUnlockNewRevision() {
        val doc = publishDigital(marker = "W7B7-STALE")
        DigitalProtection.protect(app, repo, doc.id, password)
        val oldGrant = DigitalProtection.checkPassword(app, repo, doc.id, password)

        // A verified password change is a new revision: generation, digest and lock record differ.
        val changeGrant = DigitalProtection.checkPassword(app, repo, doc.id, password)
        try {
            DigitalProtection.changePassword(app, repo, changeGrant, "W7B7-new-password")
        } finally {
            changeGrant.close()
        }
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, doc.id))
        assertThrows(PdfProtection.WrongPassword::class.java) {
            // The old authorization names bytes and a lock that no longer exist.
            DigitalProtection.unlock(app, repo, oldGrant)
        }
        oldGrant.close()
        assertEquals("a stale grant leaves no staging", emptyList<File>(), stagedPlaintext())
        assertTrue("the replacement is still encrypted", PdfProtection.isEncrypted(pdfOf(repo.getDocument(doc.id)!!)) == true)

        val fresh = DigitalProtection.checkPassword(app, repo, doc.id, "W7B7-new-password")
        val unlocked = DigitalProtection.unlock(app, repo, fresh)
        fresh.close()
        assertTrue(oracleText(pdfOf(unlocked)).contains("W7B7-STALE page 1"))
    }

    @Test
    fun InterruptedSwapDoesNotLeak() {
        val doc = publishDigital(marker = "W7B7-DEATH")
        val id = doc.id
        val canonical = pdfOf(doc)
        val before = Sha256.of(canonical)
        val plaintext = rawLatin(canonical)
        assertTrue(plaintext.contains("W7B7-DEATH"))

        // Death after the lock record, before the destructive rename: the designed fail-closed
        // damaged state. The old plaintext stays as the canonical (no copy was made) and every
        // export refuses it; nothing reached Trash or a cache.
        OpFaults.hook = { if (it == "digital_protect:lock_written") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) {
            DigitalProtection.protect(app, repo, id, password)
        }
        OpFaults.reset()
        assertEquals("the old canonical is byte-identical", before, Sha256.of(canonical))
        assertEquals("a pending transaction is never a usable state",
            PdfProtection.State.UNREADABLE, DigitalProtection.state(app, repo, id))
        assertFalse("a damaged lock is never exported", DigitalProtection.exportAllowed(app, repo, doc))
        assertTrue("no ordinary Trash entry", digitalTrashIds().isEmpty())
        assertTrue("no staging file survives the failed protection",
            File(app.filesDir, "op_staging").walkTopDown().none { it.isFile })

        // The startup pass rolls the interrupted protect back to the previous, unprotected state.
        DigitalProtection.recover(app, repo)
        assertEquals(PdfProtection.State.NONE, DigitalProtection.state(app, repo, id))
        assertFalse(File(dirOf(doc), DigitalStorage.LOCK).exists())
        assertTrue("the rolled-back canonical is still readable", rawLatin(canonical).contains("W7B7-DEATH"))

        // Death after the rename, BEFORE the manifest rewrite: the canonical is encrypted while
        // pages.v1/meta.txt still name the old plaintext. It is not a document until recovery
        // re-seals it, and it never leaks plaintext.
        OpFaults.hook = { if (it == "digital_protect:before_manifest") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) {
            DigitalProtection.protect(app, repo, id, password)
        }
        OpFaults.reset()
        assertTrue("the canonical is already encrypted", PdfProtection.isEncrypted(canonical) == true)
        assertEquals("a half-sealed revision is never a usable state",
            PdfProtection.State.UNREADABLE, DigitalProtection.state(app, repo, id))
        assertNull("a half-sealed revision is not a readable document", repo.getDocument(id))
        assertFalse("a damaged revision is never exported",
            DigitalProtection.exportAllowed(app, repo, doc))
        assertTrue("the page manifest is still the plaintext one",
            File(dirOf(doc), DigitalStorage.PAGES).readText().contains(before))
        assertTrue("no plaintext staging", stagedPlaintext().isEmpty())
        assertTrue("no ordinary Trash entry", digitalTrashIds().isEmpty())

        DigitalProtection.recover(app, repo)
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, id))
        assertTrue(repo.getDocument(id)!!.isLocked)
        assertFalse("the page manifest was re-sealed",
            File(dirOf(doc), DigitalStorage.PAGES).readText().contains(before))
        val grant = DigitalProtection.checkPassword(app, repo, id, password)
        try {
            assertTrue(oracleText(grant.previewFile()).contains("W7B7-DEATH page 1"))
        } finally {
            grant.close()
        }
        assertEquals(emptyList<File>(), stagedPlaintext())

        // Death after the pages were re-written but before the meta/seal: recovery is idempotent.
        val second = publishDigital(marker = "W7B7-DEATH2")
        OpFaults.hook = { if (it == "digital_protect:manifest") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) {
            DigitalProtection.protect(app, repo, second.id, password)
        }
        OpFaults.reset()
        assertEquals(PdfProtection.State.UNREADABLE, DigitalProtection.state(app, repo, second.id))
        DigitalProtection.recover(app, repo)
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, second.id))
    }

    @Test
    fun ProtectionThroughTheContainedEngineFacade() {
        val doc = publishDigital(marker = "W7B7-REMOTE")
        DigitalProtection.engineFactory = { context ->
            val core = PdfBoxDigitalEngine(
                context, DigitalPdfGate(),
                File(context.cacheDir, "w7b7-core-${System.nanoTime()}"),
                enforceWorkerThread = false
            )
            com.scanwhirl.app.util.pdfengine.RemoteDigitalPdfEngine(
                context, DigitalPdfGate(),
                com.scanwhirl.app.util.pdfengine.InProcessTransport(core),
                File(context.cacheDir, "w7b7-remote-${System.nanoTime()}"),
                enforceWorkerThread = false
            )
        }
        DigitalProtection.protect(app, repo, doc.id, password)
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, doc.id))
        val grant = DigitalProtection.checkPassword(app, repo, doc.id, password)
        try {
            assertTrue("the contained facade keeps the text",
                oracleText(grant.previewFile()).contains("W7B7-REMOTE page 1"))
        } finally {
            grant.close()
        }
        val unlocked = DigitalProtection.unlock(
            app, repo, DigitalProtection.checkPassword(app, repo, doc.id, password)
        )
        assertTrue(oracleText(pdfOf(unlocked)).contains("W7B7-REMOTE page 2"))
    }

    @Test
    fun ConcurrentRevisionChangeAbortsProtectionBeforeTheSwap() {
        val doc = publishDigital(marker = "W7B7-CAS")
        val id = doc.id
        val dir = dirOf(doc)
        val canonical = File(dir, DigitalStorage.PDF)
        // A concurrent editor replaces the canonical after the encryption was built, while the
        // protection transaction is inside the repository writer lock.
        DigitalProtection.beforeSwapForTests = { changedId ->
            if (changedId == id) canonical.appendBytes(byteArrayOf(0))
        }
        assertThrows(DigitalProtection.StaleRevision::class.java) {
            DigitalProtection.protect(app, repo, id, password)
        }
        DigitalProtection.resetForTests()
        installEngineFactory()
        assertFalse("the concurrent bytes were not overwritten", PdfProtection.isEncrypted(canonical) == true)
        assertTrue("the edit survived", canonical.readBytes().last() == 0.toByte())
        assertFalse("no lock record was published", File(dir, DigitalStorage.LOCK).exists())
        assertFalse("no pending record was left", File(app.filesDir, "digital_protect_v1/$id").exists())
        assertFalse("no ordinary Trash entry", digitalTrashIds().isNotEmpty())

        // A concurrent Trash move is the same class: the canonical is gone from the live root.
        val second = publishDigital(marker = "W7B7-CAS2")
        DigitalProtection.beforeSwapForTests = { changedId ->
            if (changedId == second.id) repo.moveToTrash(changedId)
        }
        assertThrows(DigitalProtection.StaleRevision::class.java) {
            DigitalProtection.protect(app, repo, second.id, password)
        }
        DigitalProtection.resetForTests()
        installEngineFactory()
        assertNull("the document is in Trash, not published", repo.getDocument(second.id))
        assertTrue("the Trash entry exists", repo.listTrash().any { it.originalId == second.id })
        assertFalse(File(app.filesDir, "digital_protect_v1/${second.id}").exists())

        // A concurrent Vault add moves the folder into its private purge area.
        val third = publishDigital(marker = "W7B7-CAS3")
        DigitalProtection.beforeSwapForTests = { changedId ->
            if (changedId == third.id) {
                val src = repo.resolveDocDir(changedId)
                val purge = repo.vaultPendingPurgeDir
                purge.mkdirs()
                if (src != null) src.renameTo(File(purge, ".digital-$changedId"))
            }
        }
        assertThrows(DigitalProtection.StaleRevision::class.java) {
            DigitalProtection.protect(app, repo, third.id, password)
        }
        DigitalProtection.resetForTests()
        installEngineFactory()
        assertNull("the moved document is not in the library", repo.getDocument(third.id))
        assertFalse("no lock record was written into a moved folder",
            File(app.filesDir, ".vault_pending_purge/.digital-${third.id}/locked.meta").exists())
    }

    @Test
    fun OversizedEncryptedOutputIsRefusedBeforeTheSwap() {
        val doc = publishDigital(marker = "W7B7-SIZE")
        val canonical = pdfOf(doc)
        val before = Sha256.of(canonical)
        DigitalProtection.maxProtectedBytesForTests = 1024
        assertThrows(IOException::class.java) {
            DigitalProtection.protect(app, repo, doc.id, password)
        }
        DigitalProtection.resetForTests()
        installEngineFactory()
        assertEquals("the plaintext canonical is untouched", before, Sha256.of(canonical))
        assertEquals("no lock record was published", PdfProtection.State.NONE,
            DigitalProtection.state(app, repo, doc.id))
        assertFalse("no pending record", File(app.filesDir, "digital_protect_v1/${doc.id}").exists())
        assertTrue("no staging file", stagedPlaintext().isEmpty())
    }

    @Test
    fun XrefStreamPlainPdfIsNotUnreadable() {
        val file = File(app.cacheDir, "w7b7-xref-${System.nanoTime()}.pdf")
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, false).use { cs ->
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                cs.newLineAtOffset(50f, 700f)
                cs.showText("W7B7-XREF page 1")
                cs.endText()
            }
            doc.document.setIsXRefStream(true)
            doc.save(file)
        }
        enableProtection()
        assertTrue("the fixture really uses an xref stream", !rawLatin(file).contains("\ntrailer\n"))
        assertEquals("a plain xref-stream PDF is plain, not unreadable",
            false, PdfProtection.isEncrypted(file))
        val doc = repo.digitalTransaction.publish(file, "Fictional xref document",
            UUID.randomUUID().toString(), ::pageRefs)
        assertEquals(PdfProtection.State.NONE, DigitalProtection.state(app, repo, doc.id))
        assertTrue("a plain xref-stream canonical may be shared",
            DigitalProtection.shareAllowed(repo.getDocument(doc.id)!!))
    }

    @Test
    fun ShareGuardRefusesAPendingDigitalProtection() {
        val doc = publishDigital(marker = "W7B7-SHARE")
        OpFaults.hook = { if (it == "digital_protect:lock_written") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) {
            DigitalProtection.protect(app, repo, doc.id, password)
        }
        OpFaults.reset()
        val pendingDoc = repo.getDocument(doc.id) ?: doc
        assertFalse("the central share guard refuses a pending swap",
            DigitalProtection.shareAllowed(pendingDoc))
        // The shell's multi-select and the viewer dock both call ShareUtils; the central guard
        // refuses before any copy is made.
        val shareRoot = File(app.cacheDir, "documents/share")
        val before = shareRoot.listFiles().orEmpty().size
        ShareUtils.share(app, pendingDoc)
        assertEquals("nothing was copied for sharing", before, shareRoot.listFiles().orEmpty().size)
        DigitalProtection.recover(app, repo)
        assertEquals(PdfProtection.State.NONE, DigitalProtection.state(app, repo, doc.id))
    }

    @Test
    fun LockedBackupRestoresEncrypted() {
        val doc = publishDigital(marker = "W7B7-BACKUP")
        DigitalProtection.protect(app, repo, doc.id, password)
        val dir = dirOf(repo.getDocument(doc.id)!!)
        val encrypted = File(dir, DigitalStorage.PDF).readBytes()
        val lock = File(dir, DigitalStorage.LOCK).readBytes()
        assertTrue(PdfProtection.isEncrypted(File(dir, DigitalStorage.PDF)) == true)

        val archive = File(app.cacheDir, "w7b7-full-${System.nanoTime()}.swbackup")
        val backup = FullBackup(app)
        backup.write(archive, "w7b7-fictional-backup-pass", FullBackup.Wrap.PASSWORD)

        File(app.filesDir, DigitalStorage.LIVE).deleteRecursively()
        File(app.filesDir, "digital_protect_v1").deleteRecursively()
        assertNull(repo.getDocument(doc.id))

        val report = backup.restore(archive, "w7b7-fictional-backup-pass")
        assertEquals("the digital document was restored", 1, report.documents)
        val restored = repo.getDocument(doc.id)
        assertNotNull("the restored authority is readable", restored)
        assertEquals(ContentKind.DIGITAL, restored!!.contentKind)
        assertTrue("the restored document is still locked", restored.isLocked)
        assertArrayEquals("the encrypted canonical is byte-identical", encrypted, File(dir, DigitalStorage.PDF).readBytes())
        assertArrayEquals("the lock record travelled with it", lock, File(dir, DigitalStorage.LOCK).readBytes())
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, doc.id))

        val grant = DigitalProtection.checkPassword(app, repo, doc.id, password)
        val unlocked = DigitalProtection.unlock(app, repo, grant)
        grant.close()
        assertEquals(PdfProtection.State.NONE, DigitalProtection.state(app, repo, doc.id))
        assertTrue("the restored text survived the round trip", oracleText(pdfOf(unlocked)).contains("W7B7-BACKUP page 2"))
    }

    @Test
    fun BackupMismatchAndOverwriteRefused() {
        // 1. A v3 archive whose digital lock record does not match a plaintext canonical is
        //    refused before any document is published; a good document on this phone is untouched.
        val good = publishDigital(marker = "W7B7-GOOD")
        val goodBytes = Sha256.of(pdfOf(good))
        val mismatch = File(app.cacheDir, "w7b7-mismatch-${System.nanoTime()}.swbackup")
        val plainForArchive = realPdf("w7b7-plain-${System.nanoTime()}.pdf", 1, "W7B7-PLAINTEXT")
        // A structurally valid lock record that names these exact plaintext bytes: the only
        // defect is that the canonical is not actually encrypted.
        val validLock = "scanwhirl-digital-lock-v1\nid=mismatch-doc\n" +
            "generation=${UUID.randomUUID()}\npdf=${Sha256.of(plainForArchive)}\nlock=${UUID.randomUUID()}\n"
        writeHandMadeV3Archive(
            mismatch, "w7b7-fictional-backup-pass", "mismatch-doc",
            rawPdf = plainForArchive,
            lockRecord = validLock.toByteArray()
        )
        val refused = FullBackup(app).restore(mismatch, "w7b7-fictional-backup-pass")
        assertEquals("no document was published from the mismatched archive", 0, refused.documents)
        assertNull(repo.getDocument("mismatch-doc"))
        assertEquals("the existing document is untouched", goodBytes, Sha256.of(pdfOf(good)))

        // 2. Restoring the same locked backup twice never overwrites the restored canonical.
        DigitalProtection.protect(app, repo, good.id, password)
        val archive = File(app.cacheDir, "w7b7-locked-${System.nanoTime()}.swbackup")
        val backup = FullBackup(app)
        backup.write(archive, "w7b7-fictional-backup-pass", FullBackup.Wrap.PASSWORD)
        val encrypted = File(dirOf(repo.getDocument(good.id)!!), DigitalStorage.PDF).readBytes()
        val first = backup.restore(archive, "w7b7-fictional-backup-pass")
        assertEquals("the second restore skips the existing document", 0, first.documents)
        assertTrue(first.docsAlreadyHere >= 1)
        assertArrayEquals("the existing encrypted bytes are not overwritten", encrypted,
            File(dirOf(repo.getDocument(good.id)!!), DigitalStorage.PDF).readBytes())
        assertEquals(PdfProtection.State.LOCKED, DigitalProtection.state(app, repo, good.id))
    }

    @Test
    fun VaultArchiveNeverAdoptsPlaintext() {
        // A digital Vault entry that claims to be locked must carry an actually encrypted
        // canonical. A validly authenticated entry with a plaintext PDF is refused at adoption.
        val sessionKey = DigitalVaultFixture.setUp(app, repo).let { DigitalVaultFixture.key() }
        val plain = realPdf("w7b7-adopt-${System.nanoTime()}.pdf", 1, "W7B7-ADOPT")
        val pages = File(app.cacheDir, "w7b7-adopt-pages.v1").apply {
            writeText("scanwhirl-pages-v1\n${Sha256.of(plain)}\n" +
                "id-1\t0\tDIGITAL\t0\t-\t0.0,0.0,595.0,842.0\t0.0,0.0,595.0,842.0\n")
        }
        val meta = File(app.cacheDir, "w7b7-adopt-meta.txt").apply {
            writeText("Fictional adopted\n1\nOther\ncontent_kind=digital-v1\n" +
                "pdf_sha256=${Sha256.of(plain)}\npdf_bytes=${plain.length()}\npdf_pages=1\n" +
                "pdf_generation=${UUID.randomUUID()}\nmin_reader=1\n" +
                "page_manifest_sha256=${Sha256.of(pages)}\n")
        }
        val lockedId = "adoptLocked${System.nanoTime()}".take(40)
        val lockedStaging = File(app.filesDir, lockedId)
        val validLock = "scanwhirl-digital-lock-v1\nid=$lockedId\n" +
            "generation=${UUID.randomUUID()}\npdf=${Sha256.of(plain)}\nlock=${UUID.randomUUID()}\n"
        buildEntry(lockedStaging, sessionKey, plain, meta, pages,
            declaredLocked = true, lockRecord = validLock.toByteArray())
        val vault = DigitalVaultFixture.store(app, repo)
        assertThrows("a plaintext PDF declared locked must be refused", Exception::class.java) {
            vault.validateStagedEntryForAdoption(lockedStaging, sessionKey)
        }

        // Negative control: the same entry declared unlocked is genuinely adopted-looking, so
        // the refusal above is about the claimed protection, not about digital entries in general.
        val openId = "adoptOpen${System.nanoTime()}".take(40)
        val openStaging = File(app.filesDir, openId)
        val openMeta = File(app.cacheDir, "w7b7-adopt-meta-open.txt").apply { writeBytes(meta.readBytes()) }
        val openPages = File(app.cacheDir, "w7b7-adopt-pages-open.v1").apply { writeBytes(pages.readBytes()) }
        buildEntry(openStaging, sessionKey, plain, openMeta, openPages,
            declaredLocked = false, lockRecord = null)
        vault.validateStagedEntryForAdoption(openStaging, sessionKey)

        // A `.swvault` whose manifest is not a GCM container is refused without publishing.
        val recovery = File(app.filesDir, "vault2/recovery.bin").readBytes()
        val recoveryCode = DigitalVaultFixture.recoveryCode
        val fake = File(app.cacheDir, "w7b7-plain.swvault")
        DataOutputStream(fake.outputStream()).use { out ->
            out.write("SWVAULT1".toByteArray())
            out.writeInt(2)
            out.writeInt(recovery.size)
            out.write(recovery)
            out.writeInt(1)
            out.writeUTF("plain-entry")
            out.writeInt(1)
            out.writeUTF("manifest.enc")
            out.writeLong(32)
            out.write(ByteArray(32) { 7 })
            out.writeInt(0)
        }
        DigitalVaultFixture.store(app, repo).wipeAll()
        assertThrows("a plaintext Vault archive must never be adopted", Exception::class.java) {
            DigitalVaultFixture.store(app, repo).importBackup(fake, recoveryCode)
        }
        assertFalse("nothing was published", File(app.filesDir, "vault2/plain-entry").exists())
    }

    @Test
    fun AutoExportNeverTakesAPendingPurgeOrDigitalVaultCopy() {
        enableProtection()
        Prefs.setAutoCopyToDocuments(app, true)
        val raster = File(repo.docsDir, "fictional_raster").apply { mkdirs() }
        File(raster, "meta.txt").writeText("Fictional raster\n1\nOther\n")
        File(raster, "scan.pdf").writeBytes(byteArrayOf(37, 80, 68, 70))
        val doc = repo.getDocument("fictional_raster")
        assertNotNull(doc)
        assertTrue("a normal raster document is exportable by the setting",
            AutoExport.shouldExport(app, repo, doc!!))
        // A plaintext original still waiting for its Vault purge is not copied out.
        File(app.filesDir, ".vault_pending_purge/fictional_raster").mkdirs()
        assertFalse("a pending Vault purge blocks the automatic copy",
            AutoExport.shouldExport(app, repo, doc))

        // A digital authority is never an implicit external copy, locked or not.
        val digital = publishDigital(marker = "W7B7-AUTO")
        assertFalse("digital output is not auto-exported",
            AutoExport.shouldExport(app, repo, repo.getDocument(digital.id)!!))
    }

    @Test
    fun DigitalPlaintextIsNotExposedThroughTheFileProvider() {
        val paths = File("src/main/res/xml/file_paths.xml")
        assertTrue("the provider paths are reachable from the test working dir", paths.isFile)
        val text = paths.readText()
        // Negative control: the raster library root is listed, so this check is not vacuous.
        assertTrue(text.contains("path=\"documents/\""))
        assertFalse("the digital roots are never shared", text.contains("digital_"))
        assertFalse("the Vault is never shared", text.contains("vault"))
        assertFalse("digital protection staging is never shared", text.contains("op_staging"))
    }

    // ---------------------------------------------------------------- hand-built archive

    /** A v3 full archive with one digital entry whose lock record does not match the PDF. */
    private fun writeHandMadeV3Archive(
        target: File,
        secret: String,
        id: String,
        rawPdf: File,
        lockRecord: ByteArray
    ) {
        val plain = File(app.cacheDir, "w7b7-inner-${System.nanoTime()}.tmp")
        DataOutputStream(plain.outputStream()).use { out ->
            fun entry(path: String, bytes: ByteArray) {
                out.writeByte(1)
                out.writeUTF(path)
                out.writeLong(bytes.size.toLong())
                out.write(bytes)
            }
            entry("manifest.json", """{"app":"ScanWhirl","format":3,"documents":1}""".toByteArray())
            entry("${DigitalStorage.LIVE}/$id/${DigitalStorage.META}",
                "Mismatched fictional entry\n1\nOther\ncontent_kind=digital-v1\n".toByteArray())
            entry("${DigitalStorage.LIVE}/$id/${DigitalStorage.PDF}", rawPdf.readBytes())
            entry("${DigitalStorage.LIVE}/$id/${DigitalStorage.PAGES}",
                "scanwhirl-pages-v1\n${Sha256.of(rawPdf)}\n".toByteArray())
            entry("${DigitalStorage.LIVE}/$id/${DigitalStorage.LOCK}", lockRecord)
            out.writeByte(0)
        }
        val salt = ByteArray(16) { 3 }
        val iterations = com.scanwhirl.app.store.vault.VaultCrypto.PBKDF2_ITERATIONS
        val key = com.scanwhirl.app.store.vault.VaultCrypto.deriveKey(secret, salt, iterations)
        try {
            java.io.DataOutputStream(java.io.BufferedOutputStream(target.outputStream())).use { raw ->
                raw.write("SWFULLB1".toByteArray())
                raw.writeByte(3)
                raw.writeByte(1)
                raw.writeInt(iterations)
                raw.writeByte(salt.size)
                raw.write(salt)
                raw.writeByte(0)
                plain.inputStream().use { input ->
                    com.scanwhirl.app.store.vault.VaultCrypto.encryptStream(input, plain.length(), raw, key)
                }
            }
        } finally {
            key.fill(0)
            plain.delete()
        }
    }

    /** Builds one encrypted Vault entry exactly as VaultStore writes it. */
    private fun buildEntry(
        dir: File,
        key: ByteArray,
        pdf: File,
        meta: File,
        pages: File,
        declaredLocked: Boolean,
        lockRecord: ByteArray?
    ) {
        val id = dir.name
        if (!dir.mkdirs()) throw IOException("Cannot create the fictional Vault entry")
        val members = linkedMapOf(
            DigitalStorage.META to meta.readBytes(),
            DigitalStorage.PAGES to pages.readBytes(),
            DigitalStorage.PDF to pdf.readBytes()
        )
        if (lockRecord != null) members[DigitalStorage.LOCK] = lockRecord
        val manifest = buildString {
            append("v2\n")
            append("kind\tdigital-v1\n")
            append("locked\t").append(if (declaredLocked) "1" else "0").append('\n')
            append("pdfsha\t").append(Sha256.of(pdf)).append('\n')
            append("pagesha\t").append(Sha256.of(pages)).append('\n')
            append("id\t").append(id).append('\n')
            append("name\t").append(b64("Fictional adopted")).append('\n')
            append("created\t1\n")
            append("added\t1\n")
            append("pages\t1\n")
            append("pdf\t").append(b64(DigitalStorage.PDF)).append('\n')
            var index = 0
            members.forEach { (name, bytes) ->
                val stored = "f%04d.enc".format(index++)
                val source = File(dir, "$name.src").apply { writeBytes(bytes) }
                com.scanwhirl.app.store.vault.VaultCrypto.encryptFile(source, File(dir, stored), key)
                source.delete()
                append("file\t").append(b64(name)).append('\t').append(stored)
                    .append('\t').append(bytes.size).append('\t').append(Sha256.of(bytes)).append('\n')
            }
        }
        com.scanwhirl.app.store.vault.VaultCrypto.encryptBytes(manifest.toByteArray(), key)
            .let { File(dir, "manifest.enc").writeBytes(it) }
    }

    private fun b64(value: String): String =
        android.util.Base64.encodeToString(value.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)

}
