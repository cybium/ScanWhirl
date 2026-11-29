package com.scanwhirl.app.store.vault

import android.os.Looper
import androidx.biometric.BiometricManager
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.ScanWhirlApp
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.SimulatedProcessDeath
import com.scanwhirl.app.store.Faults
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
 * 1.3.0 timing: ordinary Library startup does not run Vault recovery at all; the Vault screen
 * opening is the only trigger. These tests hold every recovery state at once and prove the
 * launcher leaves it untouched.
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

    /** A pending private add, a live add, and a legacy Trash copy. Returns their ids. */
    private fun everyRecoveryState(vault: VaultStore): List<String> {
        vault.setup("246810").also { vault.markConfirmationPassed() }

        // Private pending plaintext + durable marker.
        val pending = DocFixtures.saved(repo, app, pages = 1, name = "Fictional pending")
        ScanRepository.vaultPendingDelete = { false }
        vault.addDocumentWithResult(pending)
        ScanRepository.resetTestSeams()

        // A legacy interrupted add: entry + marker + live plaintext in ordinary Trash.
        val legacy = DocFixtures.saved(repo, app, pages = 1, name = "Fictional legacy")
        Faults.dieAtOp("vault:published")
        try {
            vault.addDocument(legacy)
        } catch (_: SimulatedProcessDeath) {
        }
        Faults.resetAll()
        assertNotNull(repo.moveToTrash(legacy))
        return listOf(pending, legacy)
    }

    @Test(timeout = 30_000)
    fun `ordinary Library startup leaves every Vault recovery state untouched`() {
        val vault = vault()
        val (pending, legacy) = everyRecoveryState(vault)
        val trashKey = repo.listTrash().first { it.originalId == legacy }.key
        val pendingBefore = File(repo.vaultPendingPurgeDir, pending).walkTopDown()
            .filter { it.isFile }.associate { it.name to it.readBytes().toList() }
        vault.lock()
        VaultSession.close()

        val controller = Robolectric.buildActivity(ShellActivity::class.java)
        try {
            controller.setup()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("the private plaintext is untouched", repo.vaultPendingPurgeExists(pending))
            assertTrue(
                "the pending plaintext bytes are untouched",
                pendingBefore == File(repo.vaultPendingPurgeDir, pending).walkTopDown()
                    .filter { it.isFile }.associate { it.name to it.readBytes().toList() }
            )
            assertTrue(
                "the marker is untouched",
                File(app.filesDir, "vault2/.adding-$pending").isFile
            )
            assertTrue("the Vault entry is untouched", vault.hasEntry(pending))
            assertTrue(
                "the legacy Trash copy is still listed",
                repo.listTrash().any { it.originalId == legacy }
            )
            val restored = repo.restoreFromTrash(trashKey)
            assertTrue("the legacy original is still restorable", restored.name.contains("Fictional legacy"))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `opening the Vault runs the round 3 recovery`() {
        val vault = vault()
        val (pending, legacy) = everyRecoveryState(vault)
        VaultActivity.storeOverride = vault
        VaultActivity.biometricStatusOverride = BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED

        val controller = Robolectric.buildActivity(VaultActivity::class.java)
        try {
            controller.setup()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("the valid marker purges the private plaintext", repo.vaultPendingPurgeExists(pending))
            assertFalse(
                "the valid marker purges the legacy Trash copy",
                repo.listTrash().any { it.originalId == legacy }
            )
            assertFalse(
                "the marker is cleared after the valid purge",
                File(app.filesDir, "vault2/.adding-$pending").exists()
            )
            assertTrue("the Vault entry survives", vault.hasEntry(pending))
        } finally {
            controller.destroy()
        }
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
