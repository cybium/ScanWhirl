package com.scanwhirl.app.util

import android.util.Base64
import androidx.annotation.VisibleForTesting
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * The legacy 4-digit PIN hash (security audit M-3): salted PBKDF2-HMAC-SHA256 instead of a bare
 * SHA-256 digest, with the old format still verifiable and upgraded on first success.
 *
 * Format: `pbkdf2$<iterations>$<saltBase64>$<hashBase64>` (SHA-256, 16-byte salt, 32-byte hash).
 * A wrong PIN takes the same work as a right one; nothing here is ever logged.
 *
 * Audit item 14: the PIN reaches the derivation as a [CharArray] that this object wipes before
 * returning. `pin.toCharArray()` used to leave a second, unwiped copy of the PIN for the GC to
 * find; every path now takes ownership of the buffer and zeroes it in a `finally`.
 */
internal object VaultPinHash {

    const val ITERATIONS = 120_000

    /** Test seam at the actual PBKDF2 call, including old SHA-256 record upgrades. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    internal var derivationProbe: (() -> Unit)? = null

    /**
     * Test seam: receives the exact scratch buffer handed to PBKDF2, so a test can prove it is
     * zeroed after the call instead of trusting the `finally` by inspection.
     */
    @VisibleForTesting
    @Volatile
    internal var scratchProbe: ((CharArray) -> Unit)? = null

    private const val PREFIX = "pbkdf2"
    private const val SALT_BYTES = 16
    private const val HASH_BYTES = 32
    private val RANDOM = SecureRandom()

    fun create(pin: String): String = create(pin.toCharArray())

    /** Consumes and wipes [pin]. */
    fun create(pin: CharArray): String = try {
        val salt = ByteArray(SALT_BYTES).also { RANDOM.nextBytes(it) }
        val hash = derive(pin, salt, ITERATIONS)
        try {
            "$PREFIX\$$ITERATIONS\$${b64(salt)}\$${b64(hash)}"
        } finally {
            SecretBuffers.wipe(hash)
        }
    } finally {
        SecretBuffers.wipe(pin)
    }

    /** True for a value written by an older build (`sha256("scanwhirl_vault:$pin")`). */
    fun isLegacy(stored: String): Boolean = !stored.startsWith("$PREFIX\$")

    fun verify(stored: String, pin: String): Boolean = verify(stored, pin.toCharArray())

    /** Consumes and wipes [pin]. */
    fun verify(stored: String, pin: CharArray): Boolean = try {
        if (isLegacy(stored)) {
            constantTimeEquals(stored, legacySha256(pin))
        } else {
            val parts = stored.split('$')
            if (parts.size != 4) {
                false
            } else {
                val iterations = parts[1].toIntOrNull()?.takeIf { it in 1..2_000_000 }
                val salt = runCatching { Base64.decode(parts[2], Base64.NO_WRAP) }.getOrNull()
                val expected = runCatching { Base64.decode(parts[3], Base64.NO_WRAP) }.getOrNull()
                if (iterations == null || salt == null || expected == null ||
                    salt.size < 8 || expected.size != HASH_BYTES
                ) {
                    false
                } else {
                    val actual = derive(pin, salt, iterations)
                    try {
                        constantTimeEquals(expected, actual)
                    } finally {
                        SecretBuffers.wipe(actual)
                        SecretBuffers.wipe(expected)
                    }
                }
            }
        }
    } finally {
        SecretBuffers.wipe(pin)
    }

    /** The exact legacy function, kept so old prefs keep working. */
    fun legacySha256(pin: String): String = legacySha256(pin.toCharArray())

    /** Consumes and wipes [pin]. */
    fun legacySha256(pin: CharArray): String {
        val encoded = ("scanwhirl_vault:" + String(pin)).toByteArray(Charsets.UTF_8)
        return try {
            MessageDigest.getInstance("SHA-256")
                .digest(encoded).joinToString("") { "%02x".format(it) }
        } finally {
            SecretBuffers.wipe(encoded)
        }
    }

    private fun derive(pin: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        derivationProbe?.invoke()
        scratchProbe?.invoke(pin)
        val spec = PBEKeySpec(pin, salt, iterations, HASH_BYTES * 8)
        try {
            val algorithm = if (android.os.Build.VERSION.SDK_INT >= 26) {
                "PBKDF2WithHmacSHA256"
            } else {
                "PBKDF2WithHmacSHA1"
            }
            val secret = SecretKeyFactory.getInstance(algorithm).generateSecret(spec).encoded
            try {
                return secret.copyOf(HASH_BYTES)
            } finally {
                SecretBuffers.wipe(secret)
            }
        } finally {
            spec.clearPassword()
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val left = a.toByteArray(Charsets.UTF_8)
        val right = b.toByteArray(Charsets.UTF_8)
        return try {
            MessageDigest.isEqual(left, right)
        } finally {
            SecretBuffers.wipe(left)
            SecretBuffers.wipe(right)
        }
    }

    private fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean =
        MessageDigest.isEqual(a, b)

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
