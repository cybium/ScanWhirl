package com.scanwhirl.app.hardening1

import com.scanwhirl.app.util.SecretBuffers
import com.scanwhirl.app.util.VaultPinHash
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Audit item 14 / BUILD item 3: a credential buffer this code owns is zeroed after use.
 *
 * The harm: `pin.toCharArray()` handed a copy to PBKDF2 and then let the copy reach the GC
 * unzeroed, so the PIN lived on in the heap beyond the call. Now the derivation consumes the
 * buffer and wipes it in a `finally`, including the legacy-hash upgrade path.
 *
 * Robolectric is required because the record format uses `android.util.Base64`; the test drives
 * the real hash path, not a stub.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CredentialWipeTest {

    private val captured = mutableListOf<CharArray>()

    @After
    fun tearDown() {
        VaultPinHash.scratchProbe = null
        VaultPinHash.derivationProbe = null
    }

    private fun allZero(chars: CharArray) = chars.all { it == '\u0000' }

    @Test
    fun `create wipes the caller buffer and the derivation scratch`() {
        VaultPinHash.scratchProbe = { captured += it }
        val pin = "2580".toCharArray()
        val stored = VaultPinHash.create(pin)
        assertTrue("the stored record is a salted PBKDF2 hash", stored.startsWith("pbkdf2$"))
        assertTrue("the caller's PIN buffer is zeroed", allZero(pin))
        assertTrue("the derivation scratch was observed", captured.isNotEmpty())
        assertTrue("every scratch buffer is zeroed: ${captured.size}", captured.all(::allZero))
    }

    @Test
    fun `verify wipes the buffer for both the current and the legacy record`() {
        VaultPinHash.scratchProbe = { captured += it }
        val stored = VaultPinHash.create("2580".toCharArray())

        val good = "2580".toCharArray()
        assertTrue(VaultPinHash.verify(stored, good))
        assertTrue("a successful verify zeroes the buffer", allZero(good))

        val bad = "1234".toCharArray()
        assertFalse(VaultPinHash.verify(stored, bad))
        assertTrue("a failed verify also zeroes the buffer", allZero(bad))

        val legacyRecord = VaultPinHash.legacySha256("2580".toCharArray())
        val legacyPin = "2580".toCharArray()
        assertTrue(VaultPinHash.verify(legacyRecord, legacyPin))
        assertTrue("the legacy path zeroes the buffer", allZero(legacyPin))
        assertTrue("all scratch buffers stayed zeroed", captured.all(::allZero))
    }

    @Test
    fun `the wipe helper tolerates null and clears every slot`() {
        SecretBuffers.wipe(null as CharArray?)
        val chars = charArrayOf('a', 'b')
        val bytes = byteArrayOf(1, 2, 3)
        SecretBuffers.wipe(chars)
        SecretBuffers.wipe(bytes)
        assertEquals(listOf('\u0000', '\u0000'), chars.toList())
        assertTrue("every byte is zero", bytes.all { it == 0.toByte() })
    }
}
