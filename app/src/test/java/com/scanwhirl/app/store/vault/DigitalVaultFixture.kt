package com.scanwhirl.app.store.vault

import android.app.Application
import com.scanwhirl.app.store.ScanRepository

/**
 * W7b-7 test fixture: a fully confirmed Vault with a short PBKDF2 work factor, the
 * [VaultKeys] seam (Robolectric has no hardware Keystore) and a remembered recovery code.
 */
internal object DigitalVaultFixture {

    const val PASSCODE = "246810"

    /** The code for the current fixture Vault, remembered for archive tests. */
    @Volatile
    var recoveryCode: String = ""
        private set

    fun store(app: Application, repo: ScanRepository): VaultStore =
        VaultStore(app, repo, FakeVaultKeys(), VaultPasscodeGate(), 2_000)

    /** Sets up and (by default) completes the one-time code check. Returns the unlocked store. */
    fun setUp(app: Application, repo: ScanRepository, confirm: Boolean = true): VaultStore {
        val vault = store(app, repo)
        val setup = vault.setup(PASSCODE)
        recoveryCode = setup.recoveryCode
        if (confirm) vault.markConfirmationPassed()
        return vault
    }

    fun key(): ByteArray = requireNotNull(VaultSession.keyOrNull()) { "The fixture Vault is locked" }
}
