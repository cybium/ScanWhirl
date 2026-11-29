package com.scanwhirl.app.store.vault

import android.app.Application
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.R
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.Faults
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.SimulatedProcessDeath
import org.junit.After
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
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * SECURITY_JUDGE 1.3.0 finding 2 (HIGH): the Vault original must never enter the
 * ordinary Trash, a checked purge decides the outcome, the durable marker keeps
 * retry authority, and a partial recursive delete is never reported as success.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class Sec1VaultPurgeTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository

    @Before
    fun setUp() {
        VaultSession.close()
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
    }

    @After
    fun tearDown() {
        VaultSession.close()
        ScanRepository.resetTestSeams()
        File(app.filesDir, "vault2").deleteRecursively()
        File(app.filesDir, ".vault_pending_purge").deleteRecursively()
        repo.trashDir.deleteRecursively()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    private fun VaultStore.setupConfirmed(passcode: String) =
        setup(passcode).also { markConfirmationPassed() }

    private fun store(): VaultStore = VaultStore(
        context = app,
        repo = repo,
        keys = FakeVaultKeys(),
        gate = VaultPasscodeGate(clock = { 0L }),
        iterations = 2_000
    )

    private fun marker(id: String) = File(app.filesDir, "vault2/.adding-$id")

    @Test(timeout = 30_000)
    fun `a successful add publishes the entry and never uses ordinary Trash`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional clean add")
        val vault = store()
        vault.setupConfirmed("246810")

        val result = vault.addDocumentWithResult(id)

        assertTrue("a clean add fully purged the original", result.purgeComplete)
        assertEquals(id, result.entry.id)
        assertTrue(vault.hasEntry(id))
        assertNull("the library copy is gone", repo.getDocument(id))
        assertTrue("no plaintext original is left in Trash", repo.listTrash().isEmpty())
        assertFalse("no plaintext original waits in the private area", repo.vaultPendingPurgeExists(id))
        assertFalse(marker(id).exists())
    }

    @Test(timeout = 30_000)
    fun `a failed Trash delete reports incomplete and keeps the Vault entry`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional failed Trash delete")
        val vault = store()
        vault.setupConfirmed("246810")
        ScanRepository.trashPurgeDelete = { false }
        try {
            val result = vault.addDocumentWithResult(id)
            assertFalse("a failed Trash delete must not be reported as complete", result.purgeComplete)
            assertTrue("the encrypted entry is still published", vault.hasEntry(id))

            ScanRepository.resetTestSeams()
            vault.lock()
            vault.recover()
            assertNull(repo.getDocument(id))
            assertFalse(marker(id).exists())
            assertTrue(vault.unlockWithPasscode("246810").ok)
            assertTrue(vault.openDocument(id).pdfFile.isFile)
        } finally {
            ScanRepository.resetTestSeams()
        }
    }

    @Test(timeout = 30_000)
    fun `an interrupted Vault-open recovery leaves the original restorable in Trash`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional recovery Trash")
        val vault = store()
        vault.setupConfirmed("246810")
        Faults.dieAtOp("vault:published")
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocument(id) }
        Faults.resetAll()
        // Same length: the names/sizes marker still looks valid, but the Vault copy cannot
        // be decrypted.
        val entry = File(app.filesDir, "vault2/$id")
        val payload = entry.listFiles()!!.first { it.name.startsWith("f") }
        val bytes = payload.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x5A).toByte()
        payload.writeBytes(bytes)

        vault.lock()
        Faults.dieAtOp("vault:recover:trashed")
        assertThrows(SimulatedProcessDeath::class.java) { vault.recover() }
        Faults.resetAll()

        assertNull("the Library copy is gone", repo.getDocument(id))
        val item = repo.listTrash().firstOrNull { it.originalId == id }
        assertTrue("the interrupted recovery left the original in ordinary Trash", item != null)
        val restored = repo.restoreFromTrash(item!!.key)
        assertTrue("the original is restorable", restored.name.contains("Fictional recovery Trash"))
        assertTrue("the unreadable Vault entry is kept, not used as deletion authority",
            vault.hasEntry(id))
    }

    @Test(timeout = 30_000)
    fun `an interrupted add leaves the original restorable in ordinary Trash`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional interrupted Trash")
        val vault = store()
        vault.setupConfirmed("246810")
        Faults.dieAtOp("vault:trashed")
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocument(id) }
        Faults.resetAll()
        assertNull("the Library copy is gone", repo.getDocument(id))
        assertTrue("the original is restorable in ordinary Trash",
            repo.listTrash().any { it.originalId == id })
        assertTrue("the marker is kept", marker(id).isFile)

        vault.lock()
        vault.recover()
        assertTrue("Vault open deletes the matching Trash copy",
            repo.listTrash().none { it.originalId == id })
        assertFalse(marker(id).exists())
        assertTrue(vault.hasEntry(id))
    }

    @Test(timeout = 30_000)
    fun `deleteFromTrash never claims success on a partial recursive delete`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional partial trash purge")
        val key = repo.moveToTrash(id)!!
        ScanRepository.trashPurgeDelete = { false }
        try {
            assertThrows(IOException::class.java) { repo.deleteFromTrash(key) }
            assertTrue(
                "the hidden purge entry stays on disk for startup recovery",
                repo.trashDir.listFiles()?.any { it.name.startsWith(ScanRepository.PURGE_PREFIX) } == true
            )
            assertTrue("it is no longer listed as restorable", repo.listTrash().none { it.key == key })
        } finally {
            ScanRepository.resetTestSeams()
            repo.recoverTrash()
        }
        assertFalse("recovery finishes the delete", repo.trashDir.exists() && repo.trashDir.listFiles()?.isNotEmpty() == true)
    }

    @Test(timeout = 30_000)
    fun `the honest purge message is translated in both languages`() {
        val english = app.getString(R.string.vault_added_purge_pending)
        assertTrue(
            "English must say the original is not fully removed yet",
            english.contains("could not be fully removed", ignoreCase = true) &&
                english.contains("open the Vault", ignoreCase = true)
        )
        val hiConfig = Configuration(app.resources.configuration).apply { setLocale(Locale("hi")) }
        val hindi = app.createConfigurationContext(hiConfig).resources
            .getString(R.string.vault_added_purge_pending)
        assertNotNull(hindi)
        assertTrue("Hindi must be a real translation, not the English text", hindi != english)
        assertTrue("Hindi text must be in Devanagari", hindi.any { it.code in 0x0900..0x097F })
    }
}
