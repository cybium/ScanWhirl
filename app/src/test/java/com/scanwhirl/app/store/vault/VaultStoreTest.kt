package com.scanwhirl.app.store.vault

import android.app.Application
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.scanwhirl.app.store.DocFixtures
import com.scanwhirl.app.store.Faults
import com.scanwhirl.app.store.ScanRepository
import com.scanwhirl.app.store.SimulatedProcessDeath
import com.scanwhirl.app.util.Prefs
import com.scanwhirl.app.util.Durable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.security.MessageDigest

/**
 * L2 Phase A: the encrypted Vault engine.
 *
 * The tests use the [VaultKeys] seam (Robolectric has no hardware Keystore) and a small
 * PBKDF2 iteration count for speed; the production default is asserted in [VaultCryptoTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class VaultStoreTest {

    private lateinit var app: Application
    private lateinit var repo: ScanRepository
    private lateinit var keys: FakeVaultKeys
    private var now = 0L

    private val fastIterations = 2_000

    @Before
    fun setUp() {
        VaultSession.close()
        app = ApplicationProvider.getApplicationContext()
        repo = ScanRepository(app)
        keys = FakeVaultKeys()
    }

    @After
    fun tearDown() {
        VaultSession.close()
        Faults.resetAll()
        // Keep Robolectric's app data clean for the next test class run.
        File(app.filesDir, "vault2").deleteRecursively()
        File(app.cacheDir, "vault_open").deleteRecursively()
        File(app.cacheDir, "vault_verify").deleteRecursively()
        app.getSharedPreferences("scanwhirl_prefs", 0).edit().clear().commit()
    }

    /**
     * A normal, fully set-up Vault: the one-time recovery code's four-character check already
     * passed (T18). Provisioning alone leaves a non-secret pending marker, which blocks normal
     * use until the check does pass.
     */
    private fun VaultStore.setupConfirmed(passcode: String): VaultStore.Setup =
        setup(passcode).also { markConfirmationPassed() }
    private fun store(): VaultStore = VaultStore(
        context = app,
        repo = repo,
        keys = keys,
        gate = VaultPasscodeGate(clock = { now }),
        iterations = fastIterations
    )

    @Test
    fun `manifest parser rejects invalid paths and declarations without touching storage`() {
        val vault = store()
        val roots = listOf(
            app.filesDir,
            File(app.filesDir, "vault2"),
            File(app.filesDir, "vault2/.incoming-fixture"),
            File(app.cacheDir, "vault_open"),
            File(app.cacheDir, "vault_verify")
        )
        roots.forEachIndexed { index, dir ->
            dir.mkdirs()
            File(dir, "sentinel").writeText("Fictional sentinel $index")
        }
        fun state() = roots.map(::snapshot)
        val before = state()
        val parse = VaultStore::class.java.getDeclaredMethod(
            "parseManifest", ByteArray::class.java, String::class.java
        ).apply { isAccessible = true }
        fun encoded(value: String) = Base64.encodeToString(value.toByteArray(), Base64.NO_WRAP)
        fun record(rel: String, stored: String, size: Long = 5) =
            "file\t${encoded(rel)}\t$stored\t$size\t${"0".repeat(64)}"
        fun manifest(records: List<String>, pdf: String = "document.pdf") =
            (listOf("v1", "id\tfixture", "pdf\t${encoded(pdf)}") + records).joinToString("\n").toByteArray()
        val correct = record("document.pdf", "f0000.enc")
        val invalidNames = listOf("../x", "/x", "\\x", "\u0000", "", ".", "..")
        val cases = buildList {
            invalidNames.forEach { add(manifest(listOf(record("document.pdf", it)))) }
            invalidNames.forEach { add(manifest(listOf(correct, record(it, "f0001.enc")))) }
            add(manifest(listOf(correct, record("other.pdf", "f0000.enc"))))
            add(manifest(listOf(correct, record("document.pdf", "f0001.enc"))))
            add(manifest(listOf(correct), pdf = "missing.pdf"))
            add(manifest(listOf(correct), pdf = "scan.pdf"))
            add(manifest(listOf(correct, record("page_000.jpg", "f0001.enc")), pdf = "../scan.pdf"))
            add(manifest(listOf(correct, record("large.pdf", "f0001.enc", Long.MAX_VALUE))))
            add(manifest(listOf(correct) + List(10_000) { record("p$it.jpg", "f${it + 1}.enc") }))
        }
        val refused = cases.count { bytes ->
            try {
                parse.invoke(vault, bytes, "fixture")
                false
            } catch (e: InvocationTargetException) {
                e.cause is VaultAuthException
            }
        }
        assertEquals(before, state())
        assertEquals(0, vault.count())
        assertEquals("All invalid manifests must be rejected", cases.size, refused)
    }

    @Test
    fun `a v1 page-only entry stays portable but never opens an undeclared PDF`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional page-only entry")
        assertTrue(repo.getDocument(id)!!.pdfFile.delete())
        val vault = store()
        val setup = vault.setupConfirmed("246810")
        vault.addDocument(id)
        val backup = File(app.cacheDir, "page-only.swvault")
        vault.exportBackup(backup)
        vault.wipeAll()
        val restored = store()
        assertEquals(listOf(id), restored.importBackup(backup, setup.recoveryCode).map { it.id })
        assertThrows(VaultAuthException::class.java) { restored.openDocument(id) }
        assertFalse(File(app.cacheDir, "vault_open/$id").exists())
    }

    @Test
    fun `adoption preflight authenticates payloads without publishing or writing plaintext`() {
        val goodId = DocFixtures.saved(repo, app, pages = 1, name = "Fictional valid entry")
        val badId = DocFixtures.saved(repo, app, pages = 1, name = "Fictional damaged entry")
        val vault = store()
        vault.setupConfirmed("246810")
        vault.addDocument(goodId)
        vault.addDocument(badId)
        val oldKey = VaultSession.keyOrNull()!!.copyOf()
        val staged = File(app.cacheDir, "adoption-fixture")
        val vaultRoot = File(app.filesDir, "vault2")
        val valid = File(staged, goodId)
        val damaged = File(staged, badId)
        File(vaultRoot, goodId).copyRecursively(valid)
        File(vaultRoot, badId).copyRecursively(damaged)
        val changed = damaged.listFiles()!!.first { it.name.startsWith("f") }
        val bytes = changed.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        changed.writeBytes(bytes)
        vault.wipeAll()
        val verify = File(app.cacheDir, "vault_verify").apply { mkdirs() }
        File(verify, "sentinel").writeText("Fictional verification sentinel")
        val initialStaging = snapshot(staged)
        val initialCache = snapshot(verify)
        try {
            vault.validateStagedEntryForAdoption(valid, oldKey)
            assertThrows(VaultAuthException::class.java) {
                vault.validateStagedEntryForAdoption(damaged, oldKey)
            }
            assertEquals(initialStaging, snapshot(staged))
            assertEquals(initialCache, snapshot(verify))
            assertEquals(0, vault.count())
            assertFalse(vault.isSetUp())
        } finally {
            oldKey.fill(0)
        }
    }

    @Test
    fun `reencryption refuses a damaged entry and still restores a valid entry byte for byte`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Fictional restore entry")
        val original = snapshot(File(app.filesDir, "documents/$id"))
        val old = store()
        old.setupConfirmed("246810")
        old.addDocument(id)
        val oldKey = VaultSession.keyOrNull()!!.copyOf()
        val staged = File(app.cacheDir, "reencrypt-fixture/$id")
        File(app.filesDir, "vault2/$id").copyRecursively(staged)
        val payload = staged.listFiles()!!.first { it.name.startsWith("f") }
        val validBytes = payload.readBytes()
        val damaged = validBytes.copyOf()
        damaged[damaged.lastIndex] = (damaged.last().toInt() xor 1).toByte()
        payload.writeBytes(damaged)
        old.wipeAll()
        val vault = store()
        vault.setupConfirmed("135790")
        val vaultRoot = File(app.filesDir, "vault2")
        val cache = File(app.cacheDir, "vault_verify").apply { mkdirs() }
        val open = File(app.cacheDir, "vault_open").apply { mkdirs() }
        val roots = listOf(vaultRoot, cache, open, staged.parentFile!!)
        roots.forEach { File(it, "sentinel").writeText("Fictional sentinel") }
        val before = roots.map(::snapshot)
        try {
            assertThrows(VaultAuthException::class.java) { vault.restoreEntryFromBackup(staged, oldKey) }
            assertEquals(before, roots.map(::snapshot))
            assertEquals(0, vault.count())
            assertTrue(vaultRoot.listFiles()!!.none { it.isDirectory })
            assertTrue(cache.listFiles()!!.none { it.isDirectory })

            payload.writeBytes(validBytes)
            val result = vault.restoreEntryFromBackup(staged, oldKey)
            assertFalse(result.skipped)
            assertEquals(id, result.id)
            assertEquals(original, snapshot(vault.openDocument(id).dir))
        } finally {
            oldKey.fill(0)
        }
    }

    @Test
    fun `add to vault then open gives byte-identical files and lock wipes the plaintext copy`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Aadhaar card")
        val original = snapshot(File(app.filesDir, "documents/$id"))
        val store = store()
        val setup = store.setupConfirmed("246810")

        assertEquals(24, VaultCrypto.normalizeRecoveryCode(setup.recoveryCode).length)
        assertTrue(store.isUnlocked())

        val entry = store.addDocument(id)
        assertEquals(id, entry.id)
        assertEquals("Aadhaar card", entry.name)
        assertEquals(2, entry.pageCount)
        assertTrue(entry.sizeBytes > 0)
        assertNull("the library copy is gone", repo.getDocument(id))
        assertEquals(listOf(id), store.listEntries().map { it.id })
        assertEquals(1, store.count())

        val opened = store.openDocument(id)
        assertEquals("Aadhaar card", opened.name)
        assertEquals(original, snapshot(opened.dir))
        assertEquals(2, opened.pageFiles.size)

        store.lock()
        assertFalse(store.isUnlocked())
        assertFalse("cache plaintext is wiped on lock", File(app.cacheDir, "vault_open/$id").exists())
        assertThrows(VaultLockedException::class.java) { store.openDocument(id) }
    }

    @Test
    fun `a wrong recovery code fails and the right one opens the vault`() {
        val store = store()
        val setup = store.setupConfirmed("135790")
        store.lock()

        assertFalse(store.unlockWithRecovery("AAAAAAAAAAAAAAAAAAAAAAAA"))
        assertFalse(store.isUnlocked())

        assertTrue(store.unlockWithRecovery(VaultCrypto.formatRecoveryCode(setup.recoveryCode).lowercase()))
        assertTrue(store.isUnlocked())
    }

    @Test
    fun `the biometric challenge opens the vault only when the cipher completes`() {
        val store = store()
        store.setupConfirmed("246810")
        assertFalse("a fresh setup has no fingerprint wrap yet", store.canUseBiometric())

        assertTrue(store.completeKeystoreWrap(store.beginKeystoreWrap()))
        assertTrue("the wrap makes the fingerprint available", store.canUseBiometric())
        store.lock()

        val challenge = store.beginBiometricUnlock()
        assertNotNull("the prompt gets a CryptoObject cipher", challenge.cipher)
        assertFalse("nothing is unlocked before the prompt", store.isUnlocked())

        assertTrue(store.completeBiometricUnlock(challenge))
        assertTrue(store.isUnlocked())
    }

    @Test
    fun `a vault from the previous build still unlocks with the passcode`() {
        // The previous build wrote keystore.bin with a Keystore key that no longer exists after
        // the upgrade (old alias), and no password list. Everything else is the same format.
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Old private document")
        val previous = store()
        val setup = previous.setupConfirmed("135790")
        previous.addDocument(id)
        previous.lock()

        val upgraded = VaultStore(
            context = app,
            repo = repo,
            keys = FakeVaultKeys(), // same phone, but the old Keystore key is gone
            gate = VaultPasscodeGate(),
            iterations = fastIterations
        )
        assertTrue("the vault is still set up", upgraded.isSetUp())
        assertFalse("no usable fingerprint key, so the passcode is the offer", upgraded.canUseBiometric())

        val result = upgraded.unlockWithPasscode("135790")
        assertTrue("the passcode from the previous build still opens the vault", result.ok)
        assertTrue(upgraded.isUnlocked())
        assertEquals(listOf(id), upgraded.listEntries().map { it.id })
        assertEquals(24, VaultCrypto.normalizeRecoveryCode(setup.recoveryCode).length)
    }

    @Test
    fun `an invalidated keystore key falls back to the passcode and a new wrap is created`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Passport")
        val store = store()
        store.setupConfirmed("246810")
        assertTrue(store.completeKeystoreWrap(store.beginKeystoreWrap()))
        store.addDocument(id)
        store.lock()

        keys.invalidate() // a new fingerprint/face was enrolled on the phone
        assertFalse("the dead key is not offered", store.canUseBiometric())
        assertThrows(VaultKeyInvalidatedException::class.java) { store.beginBiometricUnlock() }

        // The user unlocks with the passcode; the screen then asks the prompt for a new wrap.
        assertTrue(store.unlockWithPasscode("246810").ok)
        assertFalse("the wrap is not silently recreated without authentication", store.canUseBiometric())
        assertEquals(listOf(id), store.listEntries().map { it.id })

        assertTrue(store.completeKeystoreWrap(store.beginKeystoreWrap()))
        assertTrue(store.canUseBiometric())

        // The fresh key can unwrap the same vault key again.
        store.lock()
        assertTrue(store.completeBiometricUnlock(store.beginBiometricUnlock()))
        assertEquals(listOf(id), store.listEntries().map { it.id })
    }

    @Test
    fun `a tampered encrypted byte fails the GCM tag and leaves no decrypted copy`() {
        val id = DocFixtures.saved(repo, app, pages = 2)
        val store = store()
        store.setupConfirmed("246810")
        store.addDocument(id)

        val entryDir = File(app.filesDir, "vault2/$id")
        val payload = entryDir.listFiles()!!.first { it.name.startsWith("f") && it.name.endsWith(".enc") }
        val bytes = payload.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0x5A).toByte()
        payload.writeBytes(bytes)

        assertThrows(VaultAuthException::class.java) { store.openDocument(id) }
        assertFalse("nothing half-decrypted is left behind", File(app.cacheDir, "vault_open/$id").exists())
    }

    @Test
    fun `no page or PDF plaintext exists anywhere under filesDir vault2`() {
        val id = DocFixtures.saved(repo, app, pages = 3)
        val needles = plantPlaintextMarker(id)
        val store = store()
        store.setupConfirmed("246810")
        store.addDocument(id)

        val vault2 = File(app.filesDir, "vault2")
        val leaks = vault2.walkTopDown().filter { it.isFile }.filter { leaksPlaintext(it.readBytes(), needles) }.toList()
        assertTrue("planted plaintext leaked under vault2: $leaks", leaks.isEmpty())
        assertFalse("the original directory is gone", File(app.filesDir, "documents/$id").exists())
    }

    @Test
    fun `a wrong passcode counts through the five-try lockout and the right one resumes`() {
        val store = store()
        store.setupConfirmed("246810")
        store.lock()

        repeat(4) {
            val r = store.unlockWithPasscode("000000")
            assertFalse(r.ok)
            assertEquals(0L, r.pauseMillis)
        }
        val fifth = store.unlockWithPasscode("000000")
        assertFalse(fifth.ok)
        assertEquals(30_000L, fifth.pauseMillis)

        val blocked = store.unlockWithPasscode("246810")
        assertFalse("still paused even with the right passcode", blocked.ok)
        assertEquals(30_000L, blocked.pauseMillis)

        now = 30_000
        val resumed = store.unlockWithPasscode("246810")
        assertTrue(resumed.ok)
        assertTrue(store.isUnlocked())
    }

    @Test
    fun `pending marker sync failure leaves library intact and publishes nothing`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional sync failure")
        val before = snapshot(File(repo.docsDir, id))
        val vault = store()
        vault.setupConfirmed("246810")
        var synced = false
        Durable.beforeFileSync = { file ->
            if (file.name == ".adding-$id.tmp") {
                synced = true
                throw java.io.IOException("Fictional disk failure")
            }
        }
        try {
            assertThrows(Durable.SyncException::class.java) { vault.addDocument(id) }
        } finally {
            Durable.resetForTests()
        }
        assertTrue("Marker contents must be fsynced", synced)
        vault.lock()
        vault.recover()
        assertEquals(before, snapshot(File(repo.docsDir, id)))
        assertFalse(vault.hasEntry(id))
        assertFalse(File(app.filesDir, "vault2/.adding-$id").exists())
    }

    @Test
    fun `local pending add recovers after publish and trash once the Vault is unlocked`() {
        listOf("vault:published", "vault:trashed").forEach { step ->
            val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional interrupted add $step")
            val vault = store()
            if (!vault.isSetUp()) vault.setupConfirmed("246810") else vault.unlockWithPasscode("246810")
            Faults.dieAtOp(step)
            assertThrows(SimulatedProcessDeath::class.java) { vault.addDocument(id) }
            Faults.resetAll()
            assertTrue("S6A local provenance must precede publication", File(app.filesDir, "vault2/.adding-$id").isFile)
            vault.lock()
            // While locked the entry cannot be authenticated, so the plaintext stays.
            vault.recover()
            if (step == "vault:published") {
                assertNotNull("locked recovery keeps the last good copy", repo.getDocument(id))
            } else {
                assertTrue("the moved copy waits in the private purge area",
                    repo.vaultPendingPurgeIds().contains(id))
            }
            assertTrue(File(app.filesDir, "vault2/.adding-$id").isFile)
            assertTrue(vault.unlockWithPasscode("246810").ok)
            assertNull(repo.getDocument(id))
            assertTrue(repo.listTrash().none { it.originalId == id })
            assertFalse(File(app.filesDir, "vault2/.adding-$id").exists())
            assertTrue(vault.openDocument(id).pdfFile.isFile)
        }
    }

    @Test
    fun `startup keeps a source that changed after the Vault entry was verified`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional changed source")
        val vault = store()
        vault.setupConfirmed("246810")
        Faults.dieAtOp("vault:published")
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocument(id) }
        Faults.resetAll()

        val live = File(repo.docsDir, id)
        val page = live.listFiles()!!.first { it.name.startsWith("page_") }
        val changed = page.readBytes()
        changed[changed.size / 2] = (changed[changed.size / 2].toInt() xor 0x5A).toByte()
        page.writeBytes(changed)
        val before = snapshot(live)

        vault.lock()
        assertTrue("the unlocked recovery authenticates before deciding", vault.unlockWithPasscode("246810").ok)
        assertEquals("the changed source is never purged", before, snapshot(live))
        assertTrue("the encrypted entry is kept", vault.hasEntry(id))
        assertTrue(
            "the pending marker is kept for a later retry",
            File(app.filesDir, "vault2/.adding-$id").isFile
        )
    }

    @Test
    fun `startup keeps the source when the encrypted replacement is damaged`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional damaged entry")
        val vault = store()
        vault.setupConfirmed("246810")
        Faults.dieAtOp("vault:published")
        assertThrows(SimulatedProcessDeath::class.java) { vault.addDocument(id) }
        Faults.resetAll()

        val entry = File(app.filesDir, "vault2/$id")
        val payload = entry.listFiles()!!.first { it.name.startsWith("f") }
        val bytes = payload.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 0x7F).toByte()
        payload.writeBytes(bytes)
        val before = snapshot(File(repo.docsDir, id))

        vault.lock()
        assertTrue("the unlocked recovery reads the damaged entry", vault.unlockWithPasscode("246810").ok)
        assertEquals("the last good plaintext is kept", before, snapshot(File(repo.docsDir, id)))
        assertTrue("the damaged entry is kept for diagnosis", entry.isDirectory)
        assertTrue(
            "the pending marker is not dropped on an unauthenticated entry",
            File(app.filesDir, "vault2/.adding-$id").isFile
        )
    }

    @Test
    fun `move-in kill matrix keeps at least one copy and retries every stage`() {
        val steps = listOf(
            "vault:add:marker",
            "vault:published",
            "vault:add:source_moved",
            "vault:trashed",
            "vault:add:purged"
        )
        var current = store()
        current.setupConfirmed("246810")
        steps.forEach { step ->
            val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional move-in $step")
            Faults.dieAtOp(step)
            try {
                assertThrows(SimulatedProcessDeath::class.java) { current.addDocument(id) }
            } finally {
                Faults.resetAll()
            }
            VaultSession.close()
            val freshRepo = ScanRepository(app)
            val fresh = VaultStore(
                app, freshRepo, FakeVaultKeys(), VaultPasscodeGate(clock = { now }), 2_000
            )
            assertTrue("unlock/recover after $step", fresh.unlockWithPasscode("246810").ok)
            assertTrue(
                "at least one copy survives $step",
                fresh.hasEntry(id) || freshRepo.getDocument(id) != null
            )
            if (!fresh.hasEntry(id)) {
                fresh.addDocument(id)
            }
            assertTrue("the entry exists after retry at $step", fresh.hasEntry(id))
            fresh.openDocument(id)
            assertEquals(
                "no duplicate entry at $step",
                1,
                fresh.listEntries().count { it.id == id }
            )
            current = fresh
        }
    }

    @Test
    fun `a stale removal receipt never deletes an entry restored under the same id`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional removal receipt")
        val vault = store()
        val setup = vault.setupConfirmed("246810")
        val backup = File(app.cacheDir, "removal-receipt-${System.nanoTime()}.swvault")
        ScanRepository.vaultPendingDelete = { false }
        try {
            vault.addDocument(id)
            vault.exportBackup(backup)
            vault.removeFromVault(id)
        } finally {
            ScanRepository.resetTestSeams()
        }
        assertFalse("the old entry is gone", vault.hasEntry(id))
        assertTrue("the stale receipt survived", File(app.filesDir, "vault2/.removing-$id").isFile)

        vault.importBackup(backup, setup.recoveryCode)
        assertTrue("the restored entry has the same id", vault.hasEntry(id))
        vault.lock()
        VaultSession.close()
        val fresh = store()
        assertTrue(
            "a fresh process unlocks with the restored recovery code",
            fresh.unlockWithRecovery(setup.recoveryCode)
        )
        assertTrue("the stale receipt must not delete the new entry", fresh.hasEntry(id))
        fresh.openDocument(id)
        assertFalse(
            "the stale receipt is discarded, not acted on",
            File(app.filesDir, "vault2/.removing-$id").exists()
        )
        backup.delete()
    }

    @Test
    fun `a pending plaintext folder with a different revision is never purged`() {
        val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional pending revision")
        val vault = store()
        vault.setupConfirmed("246810")
        ScanRepository.vaultPendingDelete = { false }
        try {
            vault.addDocument(id)
        } finally {
            ScanRepository.resetTestSeams()
        }
        val pending = File(repo.vaultPendingPurgeDir, id)
        assertTrue("the fixture waits in the private purge area", pending.isDirectory)
        val page = pending.listFiles()!!.first { it.name.startsWith("page_") }
        val changed = page.readBytes()
        changed[changed.size / 2] = (changed[changed.size / 2].toInt() xor 0x33).toByte()
        page.writeBytes(changed)
        val before = snapshot(pending)

        vault.lock()
        VaultSession.close()
        val fresh = store()
        assertTrue("a fresh process unlocks", fresh.unlockWithPasscode("246810").ok)
        assertEquals("the different pending revision is kept", before, snapshot(pending))
        assertTrue("the authenticated entry is still there", fresh.hasEntry(id))
    }

    @Test
    fun `unmarked vault entries never delete matching library or trash documents`() {
        val libraryId = DocFixtures.saved(repo, app, pages = 1, name = "Fictional library collision")
        val trashId = DocFixtures.saved(repo, app, pages = 1, name = "Fictional trash collision")
        val before = snapshot(File(repo.docsDir, libraryId))
        val trashBefore = snapshot(File(repo.docsDir, trashId))
        val trashKey = repo.moveToTrash(trashId)!!
        val vault = store()
        vault.setupConfirmed("246810")
        listOf(libraryId, trashId).forEach { id ->
            File(app.filesDir, "vault2/$id").mkdirs()
            File(app.filesDir, "vault2/$id/manifest.enc").writeText("Fictional untrusted entry")
        }
        vault.lock()
        vault.recover()
        assertEquals(before, snapshot(File(repo.docsDir, libraryId)))
        assertTrue(repo.listTrash().any { it.key == trashKey })
        val restored = repo.restoreFromTrash(trashKey)
        assertEquals(trashBefore, snapshot(File(repo.docsDir, restored.id)))
    }

    @Test
    fun `incomplete published local entry never authorizes original deletion`() {
        listOf(false, true).forEach { truncate ->
            val id = DocFixtures.saved(repo, app, pages = 1, name = "Fictional incomplete entry")
            val before = snapshot(File(repo.docsDir, id))
            val vault = store()
            if (!vault.isSetUp()) vault.setupConfirmed("246810") else vault.unlockWithPasscode("246810")
            Faults.dieAtOp("vault:published")
            assertThrows(SimulatedProcessDeath::class.java) { vault.addDocument(id) }
            Faults.resetAll()
            val payload = File(app.filesDir, "vault2/$id").listFiles()!!.first { it.name.startsWith("f") }
            if (truncate) payload.writeBytes(byteArrayOf(1)) else payload.delete()
            vault.lock()
            vault.recover()
            assertEquals(before, snapshot(File(repo.docsDir, id)))
        }
    }

    @Test
    fun `process death mid-add leaves the original document intact and no half entry`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Bank statement")
        val before = snapshot(File(app.filesDir, "documents/$id"))
        val store = store()
        store.setupConfirmed("246810")

        val probe = Faults.dieAtOp("vault:verified")
        try {
            store.addDocument(id)
            fail("simulated process death expected")
        } catch (_: SimulatedProcessDeath) {
        }
        assertTrue(probe.fired)
        Faults.resetAll()

        assertNotNull("the original never left the library", repo.getDocument(id))
        assertEquals(before, snapshot(File(app.filesDir, "documents/$id")))

        val fresh = store()
        fresh.recover()
        assertFalse("no published vault entry", hasPublishedEntry(id))
        assertFalse("the abandoned staging folder is cleaned", hasStagingFolder())
    }

    @Test
    fun `a legacy four-digit PIN unlocks once and the legacy library migrates`() {
        Prefs.setVaultPin(app, "1234")
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Old private")
        repo.setVaulted(id, true)
        val store = store()

        assertTrue(store.hasLegacyPin())
        assertTrue(store.verifyLegacyPin("1234"))
        assertFalse(store.verifyLegacyPin("9999"))

        store.setupConfirmed("246810")
        assertEquals(1, store.migrateLegacyVault())
        assertNull(repo.getDocument(id))
        assertEquals(listOf(id), store.listEntries().map { it.id })
        assertTrue(store.openDocument(id).pageFiles.isNotEmpty())
    }

    @Test
    fun `a passcode must be six or more digits and setup happens once`() {
        val store = store()
        assertThrows(IllegalArgumentException::class.java) { store.setupConfirmed("12345") }
        assertThrows(IllegalArgumentException::class.java) { store.setupConfirmed("12345a") }
        store.setupConfirmed("123456")
        assertThrows(IllegalStateException::class.java) { store.setupConfirmed("654321") }
    }

    @Test
    fun `backup contains no readable page or PDF and restores byte-identically with the code`() {
        val id = DocFixtures.saved(repo, app, pages = 2, name = "Medical report")
        val needles = plantPlaintextMarker(id)
        val original = snapshot(File(app.filesDir, "documents/$id"))
        val store = store()
        val setup = store.setupConfirmed("246810")
        store.addDocument(id)

        val backup = File(app.cacheDir, "test.swvault")
        store.exportBackup(backup)
        assertTrue(backup.isFile)
        assertTrue(
            "the backup holds none of the planted plaintext marker or file prefixes",
            !leaksPlaintext(backup.readBytes(), needles)
        )

        store.wipeAll()
        assertFalse(store.isSetUp())
        keys.clear()

        val freshKeys = FakeVaultKeys()
        val fresh = VaultStore(app, repo, freshKeys, VaultPasscodeGate(clock = { now }), fastIterations)
        assertFalse("a fresh phone has no vault", fresh.isSetUp())
        assertThrows(VaultAuthException::class.java) { fresh.importBackup(backup, "AAAAAAAAAAAAAAAAAAAAAAAA") }
        assertFalse(fresh.isSetUp())

        val restored = fresh.importBackup(backup, setup.recoveryCode)
        assertEquals(listOf(id), restored.map { it.id })
        assertTrue(fresh.isSetUp())
        assertTrue(fresh.isUnlocked())
        assertEquals(original, snapshot(fresh.openDocument(id).dir))
    }

    // ------------------------------------------------------------------

    private fun snapshot(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it.isFile }.associate { f ->
            f.relativeTo(dir).invariantSeparatorsPath to
                MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        }

    private fun hasPublishedEntry(id: String): Boolean =
        File(File(app.filesDir, "vault2"), id).let { it.isDirectory && File(it, "manifest.enc").isFile }

    private fun hasStagingFolder(): Boolean =
        File(app.filesDir, "vault2").listFiles().orEmpty().any { it.name.startsWith(".incoming-") }

    /**
     * Plants a long, unique ASCII canary in the real fixture's page and PDF bytes and returns the
     * exact plaintext to look for: the canary itself plus the first 64 bytes of each planted file.
     *
     * The old check searched ciphertext for 3-4 byte format magic (%PDF, FF D8 FF, ...). Those
     * appear by chance in a few-hundred-KB ciphertext in a small percentage of runs, so the test
     * failed randomly even though encryption was sound. Searching for bytes we actually put in
     * is both sound and strictly stronger: a single unencrypted page or PDF now always fails.
     */
    private fun plantPlaintextMarker(id: String): List<ByteArray> {
        val dir = File(app.filesDir, "documents/$id")
        val marker = (
            "SW-VAULT-CANARY-" +
                java.util.UUID.randomUUID().toString().replace("-", "") +
                "-UNIQUE-PLAINTEXT-MARKER-DO-NOT-LEAK-"
            ).toByteArray(Charsets.US_ASCII)
        val needles = mutableListOf<ByteArray>(marker)
        dir.walkTopDown().filter { it.isFile && (it.name == "scan.pdf" || it.extension == "jpg") }
            .forEach { file ->
                val original = file.readBytes()
                file.writeBytes(original + marker)
                if (original.isNotEmpty()) needles += original.copyOf(minOf(64, original.size))
            }
        check(needles.size > 1) { "the fixture must contain a page or PDF to plant the marker in" }
        return needles
    }

    /** True when a byte range holds one of the exact plaintext needles we planted. */
    private fun leaksPlaintext(bytes: ByteArray, needles: List<ByteArray>): Boolean {
        fun at(needle: ByteArray): Boolean {
            if (needle.isEmpty() || needle.size > bytes.size) return false
            outer@ for (i in 0..bytes.size - needle.size) {
                for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }
        return needles.any(::at)
    }
}
