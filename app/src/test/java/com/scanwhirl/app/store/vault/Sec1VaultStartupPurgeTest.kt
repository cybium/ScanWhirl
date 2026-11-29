package com.scanwhirl.app.store.vault

import android.os.Looper
import androidx.biometric.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.Faults
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.SimulatedProcessDeath
import com.scanwhirl.app.ui.shell.ShellActivity
import com.scanwhirl.app.ui.vault.VaultActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 1.3.0 timing and placement: ordinary Library startup does not run Vault recovery; the Vault
 * screen is the only trigger. A live add and a legacy interrupted add are the fixtures.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class Sec1VaultStartupPurgeTest {

    private val app: ScanWhirlApp get() = ApplicationProvider.getApplicationContext()
    private val repo get() = app.repository

    @After
    fun tearDown() {
        VaultSession.close()
        Faults.resetAll()
        ScanRepository.resetTestSeams()
        VaultPasscodeGate.resetSharedForTests(app)
        VaultActivity.storeOverride = null
        VaultActivity.biometricStatusOverride = null
        File(app.filesDir, "vault2").deleteRecursively()
        File(app.filesDir, ".vault_pending_purge").deleteRecursively()
        repo.trashDir.deleteRecursively()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    private fun vault(): VaultStore = VaultStore(
        app, repo, FakeVaultKeys(), VaultPasscodeGate(clock = { 0L }), 2_000
    )

    private fun interrupted(vault: VaultStore, step: String, name: String): String {
        val id = DocFixtures.saved(repo, app, pages = 1, name = name)
        Faults.dieAtOp(step)
        try {
            vault.addDocument(id)
        } catch (_: SimulatedProcessDeath) {
        }
        Faults.resetAll()
        return id
    }

    private fun damagePayload(id: String) {
        val entry = File(app.filesDir, "vault2/$id")
        val payload = entry.listFiles()!!.first { it.name.startsWith("f") }
        payload.writeBytes(byteArrayOf(1))
    }

    @Test(timeout = 30_000)
    fun `ordinary Library startup leaves live add, Trash and invalid-marker states untouched`() {
        val vault = vault()
        vault.setup("246810").also { vault.markConfirmationPassed() }
        val live = interrupted(vault, "vault:published", "Fictional live add")
        val legacy = interrupted(vault, "vault:trashed", "Fictional legacy add")
        val invalid = interrupted(vault, "vault:published", "Fictional invalid marker")
        damagePayload(invalid)
        assertTrue(repo.listTrash().any { it.originalId == legacy })
        val trashKey = repo.listTrash().first { it.originalId == legacy }.key
        vault.lock()
        VaultSession.close()

        val controller = Robolectric.buildActivity(ShellActivity::class.java)
        try {
            controller.setup()
            val deadline = System.currentTimeMillis() + 10_000
            while (!app.storageRecoveryFinished.value && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue("wait for the launcher recovery pass", app.storageRecoveryFinished.value)

            // Live add: original stays in the Library, entry/marker untouched.
            assertNotNull("the live original is not moved", repo.getDocument(live))
            assertTrue("the live entry survives", vault.hasEntry(live))
            assertTrue(
                "the live marker survives",
                File(app.filesDir, "vault2/.adding-$live").isFile
            )

            // Legacy add: the ordinary-Trash copy is still there and restorable.
            assertTrue(
                "the legacy Trash copy is not moved or deleted",
                repo.listTrash().any { it.originalId == legacy }
            )
            val restored = repo.restoreFromTrash(trashKey)
            assertTrue("the legacy original is still restorable", restored.name.contains("Fictional legacy"))

            // An invalid marker is not even inspected on ordinary startup.
            assertTrue(
                "the invalid marker is untouched by startup",
                File(app.filesDir, "vault2/.adding-$invalid").isFile
            )
            assertNotNull("the invalid-marker live original is untouched", repo.getDocument(invalid))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `opening the Vault performs the 1 3 0 recovery`() {
        val vault = vault()
        vault.setup("246810").also { vault.markConfirmationPassed() }
        val live = interrupted(vault, "vault:published", "Fictional live open")
        val legacy = interrupted(vault, "vault:trashed", "Fictional legacy open")
        val invalid = interrupted(vault, "vault:published", "Fictional invalid open")
        damagePayload(invalid)
        VaultActivity.storeOverride = vault
        VaultActivity.biometricStatusOverride = BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED

        val controller = Robolectric.buildActivity(VaultActivity::class.java)
        try {
            controller.setup()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("the live add is moved/purged", repo.getDocument(live) != null)
            assertFalse(
                "the legacy Trash copy is deleted",
                repo.listTrash().any { it.originalId == legacy }
            )
            assertFalse(
                "the live marker is cleared after the valid purge",
                File(app.filesDir, "vault2/.adding-$live").exists()
            )
            assertFalse(
                "the rejected marker is removed",
                File(app.filesDir, "vault2/.adding-$invalid").exists()
            )
            assertTrue("the live entry survives", vault.hasEntry(live))
            assertTrue("the legacy entry survives", vault.hasEntry(legacy))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `a failed Trash delete reports incomplete and keeps the restorable copy`() {
        val vault = vault()
        vault.setup("246810").also { vault.markConfirmationPassed() }
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional failed Trash delete")
        ScanRepository.trashPurgeDelete = { false }
        try {
            val result = vault.addDocumentWithResult(id)
            assertFalse("the add is reported incomplete", result.purgeComplete)
        } finally {
            ScanRepository.resetTestSeams()
        }
        assertTrue("the ordinary-Trash copy remains restorable", repo.listTrash().any { it.originalId == id })
        assertTrue(vault.hasEntry(id))
    }

    @Test
    fun `recovery is referenced by the Vault screen and not by Application startup`() {
        val appSource = File("src/main/java/com/scanwhirl/app/ScanWhirlApp.kt").readText()
        assertFalse(
            "Application/Shell startup must not construct a VaultStore or run recovery",
            appSource.contains("VaultStore(") || appSource.contains("vault-purge")
        )
        val vaultSource = File(
            "src/main/java/com/scanwhirl/app/ui/vault/VaultActivity.kt"
        ).readText()
        assertTrue(
            "the Vault screen opening is the recovery call site",
            vaultSource.contains("store.recover()")
        )
    }
}
