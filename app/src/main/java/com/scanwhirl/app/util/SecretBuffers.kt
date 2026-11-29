package com.scanwhirl.app.util

/**
 * Audit item 14: a credential's mutable copies are wiped the moment their job is done.
 *
 * A `String` cannot be wiped, so the app's rule is: take the credential as a mutable buffer,
 * convert to the exact shape the crypto API needs, and zero every copy this code owns in a
 * `finally`. These helpers are deliberately tiny so call sites cannot forget the fill value.
 */
object SecretBuffers {

    /** Overwrite every byte. Null is tolerated so a cleanup `finally` stays simple. */
    fun wipe(bytes: ByteArray?) {
        bytes?.fill(0)
    }

    /** Overwrite every character. Null is tolerated so a cleanup `finally` stays simple. */
    fun wipe(chars: CharArray?) {
        chars?.fill('\u0000')
    }
}
