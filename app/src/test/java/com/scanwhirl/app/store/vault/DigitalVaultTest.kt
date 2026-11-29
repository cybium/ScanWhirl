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
        ".vault_pending_purge", "op_staging"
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
        listOf("vault_open", "vault_verify", "vault_import", "documents").forEach {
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
}
