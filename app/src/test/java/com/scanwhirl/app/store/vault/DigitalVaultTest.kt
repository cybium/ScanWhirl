package com.scanwhirl.app.store.vault

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.model.PageBox
import com.scanwhirl.app.model.PageKind
import com.scanwhirl.app.model.PageRef
import com.scanwhirl.app.model.ScanDocument
import com.scanwhirl.app.store.DigitalStorage
import com.scanwhirl.app.store.OpFaults
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.SimulatedProcessDeath
import com.scanwhirl.app.util.DigitalProtection
import com.scanwhirl.app.util.Durable
import com.scanwhirl.app.util.PdfProtection
import com.scanwhirl.app.util.Sha256
import com.scanwhirl.app.util.pdfengine.DigitalPdfGate
import com.scanwhirl.app.util.pdfengine.PdfBoxDigitalEngine
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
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
 * W7b-7 digital Vault. Harm prevented: a digital document may not leave the library before the
 * one-time recovery code is checked, a crash between the encrypted publish and the plaintext
 * purge may never create an ordinary Trash entry, and an old-version Vault or archive may never
 * open, adopt or destroy a digital entry or its key.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DigitalVaultTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private val flags get() = app.getSharedPreferences("digital_capabilities", 0)

    private val roots = listOf(
        DigitalStorage.LIVE, DigitalStorage.TRASH, DigitalStorage.ESCROW, DigitalStorage.STAGING,
        DigitalStorage.DRAFTS, "digital_protect_v1", "documents", "trash", "vault2",
        ".vault_pending_purge", "op_staging", "digital_index_v1"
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
        DigitalProtection.engineFactory = { context ->
            PdfBoxDigitalEngine(
                context, DigitalPdfGate(),
                File(context.cacheDir, "w7b7-vault-engine-${System.nanoTime()}"),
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
        roots.forEach { File(app.filesDir, it).deleteRecursively() }
        listOf("vault_open", "vault_verify", "vault_import", "vault_move", "vault_preview", "documents").forEach {
            File(app.cacheDir, it).deleteRecursively()
        }
        app.cacheDir.listFiles().orEmpty()
            .filter { it.name.startsWith("w7b7-") || it.name.startsWith("vault-backup") }
            .forEach { it.deleteRecursively() }
    }

    private fun enable() {
        flags.edit()
            .putBoolean("digital_store_read", true)
            .putBoolean("digital_import", true)
            .putBoolean(DigitalProtection.FLAG_PROTECT, true)
            .putBoolean(DigitalProtection.FLAG_VAULT, true)
            .commit()
    }

    private fun realPdf(pages: Int, marker: String): File {
        val file = File(app.cacheDir, "w7b7-vault-source-${System.nanoTime()}.pdf")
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

    private fun publishDigital(name: String = "Fictional vault report", marker: String = "W7B7-VAULT"): ScanDocument {
        enable()
        val source = realPdf(2, marker)
        return repo.digitalTransaction.publish(source, name, UUID.randomUUID().toString(), ::pageRefs)
    }

    private fun snapshot(dir: File): Map<String, String> =
        dir.listFiles().orEmpty().associate { it.name to Sha256.of(it) }

    private fun digitalTrash(): List<String> =
        repo.listTrash().filter { it.document.contentKind == com.scanwhirl.app.model.ContentKind.DIGITAL }
            .map { it.originalId }

    @Test
    fun VaultCannotMoveBeforeRecoverySave() {
        val doc = publishDigital()
        val dir = doc.pdfFile.parentFile!!
        val before = snapshot(dir)
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = false)

        // S3: the one-time recovery code has not passed its four-character check yet.
        assertTrue(vault.isConfirmationPending())
        assertThrows(VaultPendingException::class.java) { vault.addDocumentWithResult(doc.id) }
        assertNotNull("the document stays in the library", repo.getDocument(doc.id))
        assertEquals("every authoritative byte is unchanged", before, snapshot(dir))
        assertFalse(File(app.filesDir, "vault2/${doc.id}").exists())
        assertTrue("nothing waits for a purge", repo.vaultPendingPurgeIds().isEmpty())

        vault.markConfirmationPassed()
        // The feature flag gates the write separately and still leaves the library intact.
        flags.edit().putBoolean(DigitalProtection.FLAG_VAULT, false).commit()
        assertThrows(IOException::class.java) { vault.addDocumentWithResult(doc.id) }
        assertNotNull(repo.getDocument(doc.id))
        assertFalse(File(app.filesDir, "vault2/${doc.id}").exists())

        flags.edit().putBoolean(DigitalProtection.FLAG_VAULT, true).commit()
        val added = vault.addDocumentWithResult(doc.id)
        assertTrue("the encrypted entry and the plaintext purge both completed", added.purgeComplete)
        assertTrue(added.entry.digital)
        assertNull("the plaintext original left the library", repo.getDocument(doc.id))
        assertTrue(File(app.filesDir, "vault2/${doc.id}/manifest.enc").isFile)
        assertTrue("the plaintext original was purged from the private area", repo.vaultPendingPurgeIds().isEmpty())
        assertTrue("no ordinary Trash entry was ever made", digitalTrash().isEmpty())
    }

    @Test
    fun VaultCrashPurgeNeverCreatesTrash() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-CRASH")
        val id = doc.id

        // Crash right after the encrypted entry is published, before the plaintext moved.
        OpFaults.hook = { if (it == "vault:published") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocumentWithResult(id) }
        OpFaults.reset()
        assertTrue("the encrypted entry is published", File(app.filesDir, "vault2/$id/manifest.enc").isFile)
        assertNotNull("the plaintext original is still in the library", repo.getDocument(id))
        assertTrue("no ordinary Trash entry", digitalTrash().isEmpty())
        assertTrue("the digital Trash root is empty",
            DigitalStorage(app).dirs(DigitalStorage.TRASH).isEmpty())

        vault.recover()
        assertNull("recovery finished the move and purge", repo.getDocument(id))
        assertTrue("the private purge area is empty", repo.vaultPendingPurgeIds().isEmpty())
        assertTrue("no ordinary Trash entry after recovery", digitalTrash().isEmpty())
        assertTrue("the encrypted entry survives", File(app.filesDir, "vault2/$id/manifest.enc").isFile)
        assertTrue("the entry opens", vault.openDocument(id).digital)

        // Crash after the move, before the checked purge: the same invariant.
        val second = publishDigital(marker = "W7B7-CRASH2")
        OpFaults.hook = { if (it == "vault:digital_moved") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocumentWithResult(second.id) }
        OpFaults.reset()
        assertNull("the plaintext left the library", repo.getDocument(second.id))
        assertTrue("it waits in the private purge area", repo.vaultPendingPurgeIds().contains(".digital-${second.id}"))
        assertTrue("still no ordinary Trash entry", digitalTrash().isEmpty())
        vault.recover()
        assertTrue("the private purge was completed", repo.vaultPendingPurgeIds().isEmpty())
        assertTrue("no ordinary Trash entry after recovery", digitalTrash().isEmpty())
        // The bytes that were moved are the same authority; a different document's plaintext is gone.
        assertFalse("the plaintext bytes are not readable from the library",
            File(app.filesDir, "digital_documents_v1/${second.id}/scan.pdf").exists())

        // A damaged encrypted entry keeps the private plaintext: a leftover is better than
        // deleting the only original without a verified authority. No Trash entry is created.
        val third = publishDigital(marker = "W7B7-CRASH3")
        OpFaults.hook = { if (it == "vault:digital_moved") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocumentWithResult(third.id) }
        OpFaults.reset()
        val manifest = File(app.filesDir, "vault2/${third.id}/manifest.enc")
        assertTrue("the damaged fixture needs an entry", manifest.isFile)
        manifest.delete()
        vault.recover()
        assertTrue("the damaged entry's plaintext is retained privately",
            repo.vaultPendingPurgeIds().contains(".digital-${third.id}"))
        assertTrue("still no ordinary Trash entry", digitalTrash().isEmpty())
        assertTrue("still no digital Trash entry",
            DigitalStorage(app).dirs(DigitalStorage.TRASH).isEmpty())
    }

    @Test
    fun DowngradeCannotDestroyDigitalVaultKey() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-DOWNGRADE")
        vault.addDocumentWithResult(doc.id)

        val recovery = File(app.filesDir, "vault2/recovery.bin")
        val recoveryHash = Sha256.of(recovery)
        val entryManifest = File(app.filesDir, "vault2/${doc.id}/manifest.enc").readBytes()
        val key = DigitalVaultFixture.key()

        // The digital entry uses the new schema; an older build rejects it before it touches files.
        val manifest = String(VaultCrypto.decryptBytes(entryManifest, key), Charsets.UTF_8)
        assertTrue("the digital entry manifest is the new version", manifest.startsWith("v2\n"))
        assertTrue("the key wrapping is unchanged", VaultKeyWrap.isWellFormed(recovery.readBytes()))

        // An old-format (v2) Vault archive cannot be adopted over a Vault holding digital entries.
        val old = File(app.cacheDir, "w7b7-old-v2.swvault")
        DataOutputStream(old.outputStream()).use { out ->
            out.write("SWVAULT1".toByteArray())
            out.writeInt(2)
            out.writeInt(recovery.length().toInt())
            out.write(recovery.readBytes())
            out.writeInt(0) // no entries
            out.writeInt(0) // no extras
        }
        assertThrows(IllegalStateException::class.java) {
            DigitalVaultFixture.store(app, repo).importBackup(old, DigitalVaultFixture.recoveryCode)
        }
        assertEquals("the recovery key is unchanged", recoveryHash, Sha256.of(recovery))
        assertArrayEquals("the digital entry is unchanged", entryManifest,
            File(app.filesDir, "vault2/${doc.id}/manifest.enc").readBytes())

        // An old build's normal startup pass and setup attempt must not replace the Vault.
        DigitalVaultFixture.store(app, repo).recover()
        assertEquals("startup recovery leaves the key", recoveryHash, Sha256.of(recovery))
        assertArrayEquals("startup recovery leaves the entry", entryManifest,
            File(app.filesDir, "vault2/${doc.id}/manifest.enc").readBytes())
        assertThrows(IllegalStateException::class.java) {
            DigitalVaultFixture.store(app, repo).setup("135790")
        }
        assertEquals("a second setup cannot replace the key", recoveryHash, Sha256.of(recovery))
        assertTrue(DigitalVaultFixture.store(app, repo).listEntries().single().digital)
    }

    @Test
    fun DirectImportToVaultUsesEncryptedStaging() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        enable()
        val staged = realPdf(1, "W7B7-DIRECT")
        val id = "directImport1"
        val entry = vault.importStagedDigital(staged, "Fictional direct import", id, ::pageRefs)

        assertTrue("the direct import lands as a digital Vault entry", entry.digital)
        assertFalse("a plain staged PDF is not locked", entry.locked)
        assertNull("no library document was created", repo.getDocument(id))
        assertFalse(File(app.filesDir, "digital_documents_v1/$id").exists())
        assertTrue(File(app.filesDir, "vault2/$id/manifest.enc").isFile)
        val vaultBytes = File(app.filesDir, "vault2/$id").listFiles().orEmpty()
            .joinToString("") { it.readBytes().toString(Charsets.ISO_8859_1) }
        assertFalse("the Vault entry holds no page text", vaultBytes.contains("W7B7-DIRECT"))
        val opened = vault.openDocument(id)
        assertTrue("the direct import opens after Vault decryption",
            org.apache.pdfbox.Loader.loadPDF(opened.pdfFile).use {
                org.apache.pdfbox.text.PDFTextStripper().getText(it).contains("W7B7-DIRECT")
            })
        assertFalse("the plaintext assembly folder is emptied",
            File(app.cacheDir, "vault_import").listFiles().orEmpty().isNotEmpty())
        assertTrue("the caller's staged source is untouched", staged.isFile)

        // The feature gate refuses the direct import before anything is published.
        flags.edit().putBoolean(DigitalProtection.FLAG_VAULT, false).commit()
        assertThrows(IOException::class.java) {
            vault.importStagedDigital(staged, "Blocked import", "directImport2", ::pageRefs)
        }
        assertFalse(File(app.filesDir, "vault2/directImport2").exists())
    }

    @Test
    fun DigitalVaultBacksUpAndRestoresEncrypted() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-VAULT-BACKUP")
        DigitalProtection.protect(app, repo, doc.id, "W7b7-vault-pass")
        vault.addDocumentWithResult(doc.id)

        val archive = File(app.cacheDir, "w7b7-vault-${System.nanoTime()}.swvault")
        vault.exportBackup(archive)
        val raw = archive.readBytes()
        assertFalse("the Vault archive holds no page text", raw.toString(Charsets.ISO_8859_1).contains("W7B7-VAULT-BACKUP"))
        assertFalse("the Vault archive holds no PDF password", raw.toString(Charsets.ISO_8859_1).contains("W7b7-vault-pass"))

        vault.wipeAll()
        assertEquals(0, DigitalVaultFixture.store(app, repo).count())
        val entries = DigitalVaultFixture.store(app, repo)
            .importBackup(archive, DigitalVaultFixture.recoveryCode)
        assertEquals(1, entries.size)
        assertTrue("the restored entry is digital", entries.single().digital)
        assertTrue("the restored entry is still locked", entries.single().locked)
        val opened = DigitalVaultFixture.store(app, repo).openDocument(doc.id)
        assertTrue(opened.digital)
        assertTrue("the canonical is still password-protected", PdfProtection.isEncrypted(opened.pdfFile) == true)
    }

    @Test
    fun VaultAddPurgesEveryPlaintextDerivative() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-RESIDUE")
        val id = doc.id
        // Seed every derived plaintext a real import/protect would have produced.
        File(app.cacheDir, "digital_previews/$id").mkdirs()
        File(app.cacheDir, "digital_previews/$id/page0.png").writeBytes("W7B7-RESIDUE page 1".toByteArray())
        File(app.cacheDir, "documents").mkdirs()
        File(app.cacheDir, "documents/preview_$id.pdf").writeBytes("W7B7-RESIDUE page 1".toByteArray())
        File(app.filesDir, "digital_index_v1/$id").mkdirs()
        File(app.filesDir, "digital_index_v1/$id/index.txt").writeText("W7B7-RESIDUE page 1")
        val added = vault.addDocumentWithResult(id)
        assertTrue(added.purgeComplete)
        assertFalse("the page preview cache is gone",
            File(app.cacheDir, "digital_previews/$id").exists())
        assertFalse("the viewer preview is gone",
            File(app.cacheDir, "documents/preview_$id.pdf").exists())
        assertFalse("the plaintext search index is gone",
            File(app.filesDir, "digital_index_v1/$id").exists())
        val leaked = plaintextFiles(app, "W7B7-RESIDUE")
        assertTrue("no plaintext copy survives the Vault add: $leaked", leaked.isEmpty())
    }

    @Test
    fun SameLengthVaultCorruptionKeepsThePlaintext() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-CORRUPT")
        OpFaults.hook = { if (it == "vault:published") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocumentWithResult(doc.id) }
        OpFaults.reset()
        val entry = File(app.filesDir, "vault2/${doc.id}")
        val member = entry.listFiles().orEmpty().first { it.name.startsWith("f") }
        val bytes = member.readBytes()
        bytes[10] = (bytes[10].toInt() xor 1).toByte()
        member.writeBytes(bytes)
        vault.recover()
        assertNotNull("same-length corruption must not delete the plaintext",
            repo.getDocument(doc.id))
        assertTrue("no private purge was attempted", repo.vaultPendingPurgeIds().isEmpty())
        assertTrue("no ordinary Trash entry", digitalTrash().isEmpty())
    }

    @Test
    fun VaultAddRefusesAChangedSourceRevision() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-CASVAULT")
        VaultStore.beforePurgeForTests = { id ->
            if (id == doc.id) File(repo.resolveDocDir(id)!!, DigitalStorage.PDF)
                .appendBytes(byteArrayOf(0))
        }
        assertThrows(DigitalProtection.StaleRevision::class.java) {
            vault.addDocumentWithResult(doc.id)
        }
        VaultStore.beforePurgeForTests = null
        val livePdf = File(app.filesDir, "digital_documents_v1/${doc.id}/scan.pdf")
        assertTrue("the changed library revision is not purged", livePdf.isFile)
        assertEquals("the changed bytes are still there", 0.toByte(), livePdf.readBytes().last())
        assertTrue("the encrypted entry exists but no purge was made",
            File(app.filesDir, "vault2/${doc.id}/manifest.enc").isFile)
        assertTrue("no private purge", repo.vaultPendingPurgeIds().isEmpty())
        assertTrue("no Trash", digitalTrash().isEmpty())
    }

    @Test
    fun VaultBackupRefusesExistingDestination() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-OVERWRITE")
        vault.addDocumentWithResult(doc.id)
        val existing = File(app.cacheDir, "w7b7-existing.swvault").apply { writeBytes(byteArrayOf(9, 8, 7, 6)) }
        val before = existing.readBytes()
        assertThrows(IOException::class.java) { vault.exportBackup(existing) }
        assertArrayEquals("an existing destination is never replaced", before, existing.readBytes())
        // The store-level API has the same S4 gate.
        assertThrows(IOException::class.java) {
            VaultBackup.write(existing, byteArrayOf(1, 2, 3), emptyList())
        }
    }

    @Test
    fun LockedDigitalVaultEntryOpensWithPassword() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-VAULT-OPEN")
        DigitalProtection.protect(app, repo, doc.id, "W7b7-vault-pass")
        vault.addDocumentWithResult(doc.id)
        val opened = vault.openDocument(doc.id)
        val preview = DigitalProtection.previewVaultCopy(
            app, opened.pdfFile, File(opened.dir, DigitalStorage.LOCK), "W7b7-vault-pass"
        )
        assertTrue("the preview is session-private, not provider-visible",
            preview.canonicalPath.contains("vault_preview"))
        assertTrue("the locked entry opens with its password",
            org.apache.pdfbox.Loader.loadPDF(preview).use {
                org.apache.pdfbox.text.PDFTextStripper().getText(it).contains("W7B7-VAULT-OPEN page 1")
            })
        assertThrows(PdfProtection.WrongPassword::class.java) {
            DigitalProtection.previewVaultCopy(
                app, opened.pdfFile, File(opened.dir, DigitalStorage.LOCK), "wrong-password"
            )
        }
        assertFalse("a wrong password leaves no viewer copy",
            File(app.cacheDir, "documents/preview_${doc.id}.pdf").exists())
        // Relock must wipe the decrypted preview with the session.
        VaultSession.close()
        assertFalse("relock wipes the Vault preview", preview.exists())
        assertFalse("no session preview root survives",
            File(app.cacheDir, "vault_preview").listFiles().orEmpty().isNotEmpty())
        opened.dir.deleteRecursively()
    }

    @Test
    fun LockedDigitalVaultEntryCanMoveBack() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-MOVEBACK")
        DigitalProtection.protect(app, repo, doc.id, "W7b7-vault-pass")
        vault.addDocumentWithResult(doc.id)
        assertNull("the original is in the Vault only", repo.getDocument(doc.id))
        val moved = vault.moveDigitalToLibrary(doc.id)
        assertNotNull("the move-out publishes a new library document", repo.getDocument(moved.id))
        assertTrue("it is still locked", moved.isLocked)
        assertFalse("the Vault entry is gone", vault.hasEntry(doc.id))
        assertTrue("the library copy is a digital authority",
            repo.getDocument(moved.id)!!.contentKind == com.scanwhirl.app.model.ContentKind.DIGITAL)
        val grant = DigitalProtection.checkPassword(app, repo, moved.id, "W7b7-vault-pass")
        val unlocked = DigitalProtection.unlock(app, repo, grant)
        grant.close()
        assertTrue("the text survived the move-out",
            org.apache.pdfbox.Loader.loadPDF(unlocked.pdfFile).use {
                org.apache.pdfbox.text.PDFTextStripper().getText(it).contains("W7B7-MOVEBACK page 2")
            })
    }

    @Test
    fun MoveOutKillAtEveryStageLeavesOneCopy() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-MOVEKILL")
        DigitalProtection.protect(app, repo, doc.id, "W7b7-vault-pass")
        vault.addDocumentWithResult(doc.id)

        // Kill while the library copy is being assembled: no library doc, both the
        // encrypted entry and the durable receipt remain.
        OpFaults.hook = { if (it == "digital:restore_member:pages.v1") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) { vault.moveDigitalToLibrary(doc.id) }
        OpFaults.reset()
        assertTrue("the Vault entry survives", File(app.filesDir, "vault2/${doc.id}/manifest.enc").isFile)
        assertTrue("the move-out receipt survives",
            File(app.filesDir, "vault2/.moving-${doc.id}").isFile)
        assertEquals("no library copy is visible", 0, repo.listDocuments().count { it.id != doc.id })

        val moved = vault.moveDigitalToLibrary(doc.id)
        assertNotNull("the retry publishes one library copy", repo.getDocument(moved.id))
        assertFalse("the Vault entry is removed only after publication", vault.hasEntry(doc.id))
        assertFalse("the receipt is finished", File(app.filesDir, "vault2/.moving-${doc.id}").exists())
        assertEquals("exactly one library document", 1,
            repo.listDocuments().count { it.contentKind == com.scanwhirl.app.model.ContentKind.DIGITAL })

        // Kill after the sealed staging is ready but before its rename: the retry replays
        // the sealed staging and never creates a second library document.
        val second = publishDigital(marker = "W7B7-MOVEKILL2")
        vault.addDocumentWithResult(second.id)
        OpFaults.hook = { if (it == "digital:before_rename") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) { vault.moveDigitalToLibrary(second.id) }
        OpFaults.reset()
        assertTrue("the Vault entry survives a pre-rename kill",
            File(app.filesDir, "vault2/${second.id}/manifest.enc").isFile)
        val replay = vault.moveDigitalToLibrary(second.id)
        assertNotNull(repo.getDocument(replay.id))
        assertFalse(vault.hasEntry(second.id))
        assertEquals("still exactly two library documents", 2,
            repo.listDocuments().count { it.contentKind == com.scanwhirl.app.model.ContentKind.DIGITAL })
    }

    @Test
    fun FullBackupRasterRestoreKillLeavesNoVisibleDocumentAndRetries() {
        val id = "fictionalRasterRestore"
        val dir = File(app.filesDir, "documents/$id").apply { mkdirs() }
        File(dir, "meta.txt").writeText("Fictional restore doc\n1000\nOther\n")
        File(dir, "scan.pdf").writeBytes(byteArrayOf(37, 80, 68, 70))
        File(dir, "page_000.jpg").writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3))
        val archive = File(app.cacheDir, "w7b7-raster-restore.swbackup")
        com.scanwhirl.app.store.backup.FullBackup(app).write(
            archive, "w7b7-fictional-backup-pass", com.scanwhirl.app.store.backup.FullBackup.Wrap.PASSWORD
        )
        dir.deleteRecursively()
        assertNull(repo.getDocument(id))

        OpFaults.hook = { if (it == "fullbackup:raster_before_publish") throw SimulatedProcessDeath(it) }
        assertThrows(SimulatedProcessDeath::class.java) {
            com.scanwhirl.app.store.backup.FullBackup(app)
                .restore(archive, "w7b7-fictional-backup-pass")
        }
        OpFaults.reset()
        assertNull("a killed restore never exposes half a document", repo.getDocument(id))
        assertTrue("no hidden restore staging is left live",
            File(app.filesDir, "documents").listFiles().orEmpty().none { it.name.startsWith(".restore-") })

        val report = com.scanwhirl.app.store.backup.FullBackup(app)
            .restore(archive, "w7b7-fictional-backup-pass")
        assertEquals("the retry restores the document", 1, report.documents)
        assertNotNull(repo.getDocument(id))
    }

        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-FULLVAULT")
        vault.addDocumentWithResult(doc.id)
        val archive = File(app.cacheDir, "w7b7-full-vault.swbackup")
        val backup = com.scanwhirl.app.store.backup.FullBackup(app, vault)
        backup.write(archive, "w7b7-fictional-vault-pass", com.scanwhirl.app.store.backup.FullBackup.Wrap.PASSWORD)
        val version = java.io.DataInputStream(archive.inputStream()).use { input ->
            val magic = ByteArray(8).also { input.readFully(it) }
            assertEquals("SWFULLB1", String(magic, Charsets.UTF_8))
            input.readUnsignedByte()
        }
        assertEquals("a digital Vault entry forces the v3 container", 3, version)
        // A 1.3.0 reader accepts only 1..2 and refuses at the header before touching any file.
        val oldReaderRejects = runCatching {
            java.io.DataInputStream(archive.inputStream()).use { input ->
                input.readFully(ByteArray(8)); val v = input.readUnsignedByte()
                if (v !in 1..2) throw IOException("Unsupported backup version")
            }
        }.isFailure
        assertTrue("an old reader rejects the v3 archive before mutation", oldReaderRejects)
        vault.wipeAll()
        val report = com.scanwhirl.app.store.backup.FullBackup(app, DigitalVaultFixture.store(app, repo))
            .restore(archive, "w7b7-fictional-vault-pass")
        assertTrue("the Vault entry is restored", report.vaultEntries >= 1)
        val restored = DigitalVaultFixture.store(app, repo)
        assertTrue(restored.unlockWithRecovery(DigitalVaultFixture.recoveryCode))
        val entries = restored.listEntries()
        assertTrue(entries.any { it.digital })
    }

    @Test
    fun EmptyVaultRefusesV2ArchiveWithDigitalManifest() {
        val vault = DigitalVaultFixture.setUp(app, repo, confirm = true)
        val doc = publishDigital(marker = "W7B7-V2GATE")
        vault.addDocumentWithResult(doc.id)
        val entry = File(app.filesDir, "vault2/${doc.id}")
        val recovery = File(app.filesDir, "vault2/recovery.bin").readBytes()
        // An old writer would produce a v2 container; it must not let this build adopt the
        // digital manifest through a downgraded header.
        val archive = File(app.cacheDir, "w7b7-v2-digital.swvault")
        VaultBackup.write(archive, recovery, listOf(entry))
        vault.wipeAll()
        assertThrows(VaultAuthException::class.java) {
            DigitalVaultFixture.store(app, repo).importBackup(archive, DigitalVaultFixture.recoveryCode)
        }
        assertFalse("nothing was published from the downgraded archive",
            File(app.filesDir, "vault2/${doc.id}").exists())
    }

    private fun plaintextFiles(app: Application, marker: String): List<String> {
        val needle = marker.toByteArray()
        val roots = listOf(app.cacheDir, app.filesDir)
        return roots.flatMap { root ->
            root.walkTopDown().filter { it.isFile && !it.name.startsWith("w7b7-") &&
                !it.canonicalPath.contains("${File.separator}vault2${File.separator}") }
                .filter { file ->
                    runCatching { file.readBytes().indexOfSlice(needle) >= 0 }.getOrDefault(false)
                }.map { it.absolutePath }.toList()
        }
    }

    private fun ByteArray.indexOfSlice(needle: ByteArray): Int {
        if (needle.isEmpty() || size < needle.size) return -1
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
